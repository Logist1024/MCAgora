package dev.mcagora.market;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.economy.TradeFeeMath;
import dev.mcagora.economy.Wallet;
import dev.mcagora.special.SpecialItemService;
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
                            TaskService.ProgressOutcome sellerTasks, long pendingId) {}
    public record ListResult(long listingId, long expireAt) {}
    public record Receipt(long listingId, String status, long pendingId, long paidCents,
                          long sellerNetCents, long baseTaxCents, long guildFeeCents, long settledAt) {}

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
    private volatile Map<Long, ListingView> active = new ConcurrentHashMap<>();

    public MarketService(Database db, WriteQueue queue, DataCache cache,
                         Supplier<MarketRules> rules, RealFundPool fundPool,
                         TradeProgressHook tradeHook) {
        this.queue = queue;
        this.cache = cache;
        this.rules = rules;
        this.fundPool = fundPool;
        this.tradeHook = tradeHook;
    }

    // ---------- 启动加载 / 缓存 ----------

    /** 每张挂单只能成交或退回一次；pending 行会流转，保留编号而非级联删除凭证。 */
    public static void install(Connection c) throws SQLException {
        try (var st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE market_receipts(
                      listing_id INTEGER PRIMARY KEY REFERENCES market_listings(id),
                      pending_id INTEGER NOT NULL UNIQUE CHECK(pending_id>0),
                      paid_cents INTEGER NOT NULL CHECK(paid_cents>=0),
                      seller_net_cents INTEGER NOT NULL CHECK(seller_net_cents>=0),
                      base_tax_cents INTEGER NOT NULL CHECK(base_tax_cents>=0),
                      guild_fee_cents INTEGER NOT NULL CHECK(guild_fee_cents>=0),
                      settled_at INTEGER NOT NULL,
                      CHECK(paid_cents=seller_net_cents+base_tax_cents+guild_fee_cents)
                    ) STRICT
                    """);
        }
        SpecialItemService.install(c);
    }

    /** 仅交易双方可以查到成交或退货凭证。 */
    public CompletableFuture<Result<Receipt>> receipt(UUID owner, long listingId) {
        return queue.submit(c -> {
            try (var ps = c.prepareStatement("""
                    SELECT l.status,r.pending_id,r.paid_cents,r.seller_net_cents,r.base_tax_cents,
                           r.guild_fee_cents,r.settled_at
                    FROM market_receipts r JOIN market_listings l ON l.id=r.listing_id
                    WHERE l.id=? AND (l.buyer_uuid=? OR l.seller_uuid=?)
                    """)) {
                ps.setLong(1, listingId);
                ps.setString(2, Ids.fmt(owner));
                ps.setString(3, Ids.fmt(owner));
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return Result.fail("market.receipt-missing");
                    return Result.success(new Receipt(listingId, rs.getString(1), rs.getLong(2), rs.getLong(3),
                            rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7)));
                }
            }
        });
    }

    public void loadCacheNow() throws Exception {
        var result = queue.joinNow(conn -> {
            var loaded = new ConcurrentHashMap<Long, ListingView>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT l.id, l.seller_uuid, IFNULL(p.name,'?'), l.item_bytes, l.item_name, "
                            + "l.unit_price_cents, l.quantity, l.created_at, l.expire_at "
                            + "FROM market_listings l LEFT JOIN players p ON p.uuid=l.seller_uuid "
                            + "WHERE l.status='ACTIVE'")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ListingView v = readView(rs);
                        loaded.put(v.id(), v);
                    }
                }
            }
            active = loaded;
            return Result.success(null);
        });
        if (!result.ok) throw new IllegalStateException("市场缓存加载失败: " + result.code);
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
        ListingView[] patch = new ListingView[1];
        byte[] template = itemBytes == null ? null : itemBytes.clone();
        return queue.submitTx(() -> publishListing(patch[0]), conn -> {
            var r = listInTx(conn, seller, template, itemName, quantity, unitPriceCents, now);
            if (!r.ok) return Result.fail(r.code, r.args);
            patch[0] = r.value;
            return Result.success(new ListResult(r.value.id(), r.value.expireAt()));
        });
    }

    /** 由扣物用例在自己的事务中调用；失败不改物品归属，成功后须在提交回调发布快照。 */
    public Result<ListingView> listInTx(Connection conn, UUID seller, byte[] itemBytes, String itemName,
                                        int quantity, long unitPriceCents, long now) throws SQLException {
        if (conn.getAutoCommit()) throw new SQLException("上架需要事务");
        if (quantity < 1 || quantity > 512 || unitPriceCents <= 0 || unitPriceCents > Long.MAX_VALUE / quantity
                || itemBytes == null || itemBytes.length == 0 || itemName == null) {
            return Result.fail("market.invalid-input");
        }
        if (!Ledger.accountExists(conn, seller)) return Result.fail("market.no-account");
        if (DeliveryService.hasEscrow(conn, seller)) return Result.fail("market.escrow-block");
        MarketRules r = rules.get();
        long expireAt = Math.addExact(now, Math.multiplyExact(r.listingHours(), 3_600_000L));
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM market_listings WHERE seller_uuid=? AND status='ACTIVE'")) {
            ps.setString(1, Ids.fmt(seller));
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getInt(1) >= r.maxListingsPerPlayer()) {
                    return Result.fail("market.list-limit", r.maxListingsPerPlayer());
                }
            }
        }
        long id;
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO market_listings(seller_uuid, item_bytes, item_name, "
                        + "unit_price_cents, quantity, created_at, expire_at) VALUES(?,?,?,?,?,?,?)")) {
            ps.setString(1, Ids.fmt(seller));
            ps.setBytes(2, itemBytes);
            ps.setString(3, itemName);
            ps.setLong(4, unitPriceCents);
            ps.setInt(5, quantity);
            ps.setLong(6, now);
            ps.setLong(7, expireAt);
            if (ps.executeUpdate() != 1) throw new SQLException("未写入挂单");
            id = lastId(conn);
        }
        AuditLog.write(conn, now, Ids.fmt(seller), AuditLog.MARKET_LIST, unitPriceCents,
                "listing:" + id, itemName + " x" + quantity);
        return Result.success(new ListingView(id, seller, nameOf(conn, seller), itemBytes.clone(),
                itemName, unitPriceCents, quantity, now, expireAt));
    }

    /** 仅在队列提交回调中调用。 */
    public void publishListing(ListingView v) {
        active.put(v.id(), v);
    }

    // ---------- 取消（免费；物品经统一投递退还：在线优先背包，否则邮箱/托管） ----------

    public CompletableFuture<Result<Void>> cancel(UUID actor, long listingId, long now) {
        return queue.submitTx(() -> active.remove(listingId), conn -> {
            ListingRow row = listingRow(conn, listingId);
            if (row == null || !"ACTIVE".equals(row.status)) return Result.fail("market.not-active");
            if (!Ids.fmt(actor).equals(row.sellerUuid)) return Result.fail("market.not-owner");
            markStatus(conn, listingId, "CANCELLED", null, 0);
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.MARKET_CANCEL, null,
                    "listing:" + listingId, row.itemName() + " x" + row.quantity);
            returnToSeller(conn, row, now);
            return Result.success(null);
        });
    }

    // ---------- 购买（成交同事务，§4.3/§8.2/§3.8） ----------

    public CompletableFuture<Result<BuyResult>> buy(UUID buyer, long listingId, long now) {
        // 补丁只属于本次调用。失败或 COMMIT 抛错时不能留到下一笔成功操作再发布。
        List<AccountView> accounts = new ArrayList<>(2);
        List<GuildSnapshot> guilds = new ArrayList<>(1);
        return queue.submitTx(() -> {
            accounts.forEach(cache::putAccount);
            guilds.forEach(cache::putGuild);
            active.remove(listingId);
        }, conn -> {
            ListingRow row = listingRow(conn, listingId);
            if (row == null || !"ACTIVE".equals(row.status)) return Result.fail("market.not-active");
            if (row.expireAt <= now) return Result.fail("market.expired");
            if (Ids.fmt(buyer).equals(row.sellerUuid)) return Result.fail("market.self-buy");
            if (!Ledger.accountExists(conn, buyer)) return Result.fail("market.no-account");
            UUID seller = Ids.parse(row.sellerUuid);
            if (row.quantity < 1 || row.quantity > 512 || row.unitPriceCents <= 0
                    || row.unitPriceCents > Long.MAX_VALUE / row.quantity) return Result.fail("market.invalid-input");
            long total = row.unitPriceCents * row.quantity;

            int feePermille = RealFundPool.sellerFeePermille(conn, row.sellerUuid);
            TradeFeeMath.Breakdown breakdown = TradeFeeMath.compute(total,
                    rules.get().baseTaxPermille(), feePermille);
            String op = "market:" + listingId;
            if (Wallet.receipt(conn, buyer, op) != null || Wallet.receipt(conn, seller, op) != null) {
                return Result.fail("market.operation-conflict");
            }
            var debit = Wallet.debit(conn, buyer, op, total, AuditLog.MARKET_BUY, now);
            if (!debit.ok) {
                return "wallet.insufficient".equals(debit.code) ? Result.fail("market.insufficient", Money.format(total))
                        : Result.fail(debit.code, debit.args);
            }
            markStatus(conn, listingId, "SOLD", Ids.fmt(buyer), now);
            // 卖家实得即时入账（离线一致，§4.3）
            var credit = Wallet.credit(conn, seller, op, breakdown.sellerNetCents(), AuditLog.MARKET_SOLD,
                    now, Math.addExact(breakdown.baseTaxCents(), breakdown.guildFeeCents()));
            if (!credit.ok) return Result.fail(credit.code, credit.args);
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
                if (fundPool.chargeSellerFee(conn, row.sellerUuid, total, now) != breakdown.guildFeeCents()) {
                    throw new SQLException("公会实际到账与应收不符");
                }
                int gid = RealFundPool.guildIdOfMember(conn, row.sellerUuid);
                if (gid >= 0) {
                    GuildSnapshot snap = dev.mcagora.guild.GuildService.snapshotOf(conn, gid);
                    if (snap != null) guilds.add(snap);
                }
            }
            // 买家发货（统一模式：扣款与待投递同事务）
            long pendingId = DeliveryService.enqueue(conn, buyer, row.itemBytes, row.itemName, row.quantity,
                    DeliveryService.REASON_MARKET_PURCHASE, now);
            recordReceipt(conn, listingId, pendingId, breakdown, now);
            // 交易类任务进度（买家/卖家双向；对手方当日去重、自买无成交）
            TaskService.TradeOutcome tradeTasks = tradeHook == null ? null : tradeHook.onTrade(conn, buyer, seller, now);
            if (tradeTasks == null) tradeTasks = TaskService.TradeOutcome.NONE;
            // 余额补丁在提交后回填（缓存只在 COMMIT 成功后更新）
            accounts.add(Ledger.snapshot(conn, buyer));
            accounts.add(Ledger.snapshot(conn, seller));
            return Result.success(new BuyResult(listingId, total, breakdown.sellerNetCents(),
                    breakdown.baseTaxCents(), breakdown.guildFeeCents(),
                    seller, nameOf(conn, seller), tradeTasks.buyer(), tradeTasks.seller(), pendingId));
        });
    }

    // ---------- 过期下架清扫（48 小时，§8.5） ----------

    /** 下架过期挂单并经统一投递退还卖家；返回过期数量。 */
    public CompletableFuture<Integer> sweepExpired(long now) {
        List<ListingRow> expired = new ArrayList<>();
        return queue.submitTx(() -> expired.forEach(row -> active.remove(row.id)), conn -> {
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
                returnToSeller(conn, row, now);
                count++;
            }
            return Result.success(count);
        }).thenApply(r -> {
            if (!r.ok) throw new IllegalStateException("过期挂单处理失败: " + r.code);
            return r.value;
        });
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
                "UPDATE market_listings SET status=?, buyer_uuid=?, sold_at=? WHERE id=? AND status='ACTIVE'")) {
            ps.setString(1, status);
            if (buyer == null) ps.setNull(2, java.sql.Types.VARCHAR);
            else ps.setString(2, buyer);
            if (soldAt <= 0) ps.setNull(3, java.sql.Types.INTEGER);
            else ps.setLong(3, soldAt);
            ps.setLong(4, id);
            if (ps.executeUpdate() != 1) throw new SQLException("挂单已变化");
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

    private static void returnToSeller(Connection c, ListingRow row, long now) throws SQLException {
        long pendingId = DeliveryService.enqueue(c, Ids.parse(row.sellerUuid), row.itemBytes,
                row.itemName, row.quantity, DeliveryService.REASON_MARKET_RETURN, now);
        recordReceipt(c, row.id, pendingId, new TradeFeeMath.Breakdown(0, 0, 0, 0), now);
    }

    private static void recordReceipt(Connection c, long listingId, long pendingId,
                                      TradeFeeMath.Breakdown amounts, long now) throws SQLException {
        try (var ps = c.prepareStatement("""
                INSERT INTO market_receipts(listing_id, pending_id, paid_cents, seller_net_cents,
                                            base_tax_cents, guild_fee_cents, settled_at)
                VALUES(?,?,?,?,?,?,?)
                """)) {
            ps.setLong(1, listingId);
            ps.setLong(2, pendingId);
            ps.setLong(3, amounts.grossCents());
            ps.setLong(4, amounts.sellerNetCents());
            ps.setLong(5, amounts.baseTaxCents());
            ps.setLong(6, amounts.guildFeeCents());
            ps.setLong(7, now);
            if (ps.executeUpdate() != 1) throw new SQLException("未写入市场结算凭证");
        }
    }
}
