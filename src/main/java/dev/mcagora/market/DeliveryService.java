package dev.mcagora.market;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 发货统一模式（Phase 3 起，§4.6/任务书）：扣款与"待投递记录"同事务落库；
 * 主线程投递到背包，失败或中途崩溃由对账/清扫兜底转入离线邮箱；邮箱满则进
 * "市场托管"，腾出空间后自动转入。物品永不复制（宁丢勿刷方向：
 * 从托管交到玩家手里一律"先删托管记录、再给物品"，给不完回邮箱）。
 *
 * 本类无 Bukkit 依赖：item_bytes 是主线程序列化的不透明字节（ItemCodec），
 * 领域层只做记录与流转；真正的背包读写在上层 DeliveryFlow。
 */
public final class DeliveryService {

    public static final String REASON_SHOP = "SHOP";
    public static final String REASON_MARKET_PURCHASE = "MARKET_PURCHASE";
    public static final String REASON_MARKET_RETURN = "MARKET_RETURN";

    /** 待投递/邮箱/托管行视图（item 对上层不透明）。 */
    public record ItemRow(long id, UUID owner, byte[] itemBytes, String itemName,
                          int quantity, String reason, long createdAt) {}

    private final Database db;
    private final WriteQueue queue;
    private final java.util.function.Supplier<MarketRules> rules;

    public DeliveryService(Database db, WriteQueue queue,
                           java.util.function.Supplier<MarketRules> rules) {
        this.db = db;
        this.queue = queue;
        this.rules = rules;
    }

    // ---------- 事务内静态工具（供 MarketService/ShopService 在同一事务内调用） ----------

    /** 待投递记录（delivered=0），与扣款同事务。 */
    public static long enqueue(Connection c, UUID target, byte[] itemBytes, String itemName,
                               int quantity, String reason, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO pending_deliveries(target_uuid, item_bytes, item_name, quantity, "
                        + "reason, created_at) VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, Ids.fmt(target));
            ps.setBytes(2, itemBytes);
            ps.setString(3, itemName);
            ps.setInt(4, quantity);
            ps.setString(5, reason);
            ps.setLong(6, now);
            ps.executeUpdate();
            AuditLog.write(c, now, "server", AuditLog.DELIVER_PENDING, null,
                    Ids.fmt(target), reason + " " + itemName + " x" + quantity);
            return lastId(c);
        }
    }

    /** 邮箱插入（容量检查由调用方负责；超容量走 escrow）。 */
    public static void mailInsert(Connection c, UUID owner, byte[] itemBytes, String itemName,
                                  int quantity, String reason, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO mail_items(owner_uuid, item_bytes, item_name, quantity, reason, "
                        + "created_at) VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, Ids.fmt(owner));
            ps.setBytes(2, itemBytes);
            ps.setString(3, itemName);
            ps.setInt(4, quantity);
            ps.setString(5, reason);
            ps.setLong(6, now);
            ps.executeUpdate();
        }
        AuditLog.write(c, now, "server", AuditLog.MAIL_IN, null, Ids.fmt(owner),
                reason + " " + itemName + " x" + quantity);
    }

    /** 邮箱满时的托管插入（不丢失，腾空间后自动转入邮箱）。 */
    public static void escrowInsert(Connection c, UUID owner, byte[] itemBytes, String itemName,
                                    int quantity, String reason, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO market_escrow(owner_uuid, item_bytes, item_name, quantity, reason, "
                        + "created_at) VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, Ids.fmt(owner));
            ps.setBytes(2, itemBytes);
            ps.setString(3, itemName);
            ps.setInt(4, quantity);
            ps.setString(5, reason);
            ps.setLong(6, now);
            ps.executeUpdate();
        }
        AuditLog.write(c, now, "server", AuditLog.ESCROW_HOLD, null, Ids.fmt(owner),
                reason + " " + itemName + " x" + quantity);
    }

    /** 物品落箱统一入口：邮箱有空间进邮箱，满则托管（绝不丢弃）。 */
    public static void toMailOrEscrow(Connection c, UUID owner, byte[] itemBytes, String itemName,
                                      int quantity, String reason, long now,
                                      int mailCapacity) throws SQLException {
        if (mailCount(c, owner) < mailCapacity) {
            mailInsert(c, owner, itemBytes, itemName, quantity, reason, now);
        } else {
            escrowInsert(c, owner, itemBytes, itemName, quantity, reason, now);
        }
    }

    public static int mailCount(Connection c, UUID owner) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM mail_items WHERE owner_uuid=?")) {
            ps.setString(1, Ids.fmt(owner));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** 玩家名下存在托管物品 = "邮箱未清空前不可上架"（§4.6，裁决见 D-016）。 */
    public static boolean hasEscrow(Connection c, UUID owner) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM market_escrow WHERE owner_uuid=? LIMIT 1")) {
            ps.setString(1, Ids.fmt(owner));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** 取走一条待投递记录（delivered=0 中最旧一条）；返回 null 表示无。 */
    public static ItemRow takePending(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, target_uuid, item_bytes, item_name, quantity, reason, created_at "
                        + "FROM pending_deliveries WHERE delivered=0 ORDER BY id LIMIT 1")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                ItemRow row = readRow(c, rs.getLong(1), rs.getString(2), rs.getBytes(3),
                        rs.getString(4), rs.getInt(5), rs.getString(6), rs.getLong(7));
                try (PreparedStatement del = c.prepareStatement(
                        "DELETE FROM pending_deliveries WHERE id=?")) {
                    del.setLong(1, row.id());
                    del.executeUpdate();
                }
                return row;
            }
        }
    }

    private static ItemRow readRow(Connection c, long id, String owner, byte[] bytes,
                                   String name, int qty, String reason, long createdAt)
            throws SQLException {
        return new ItemRow(id, Ids.parse(owner), bytes, name, qty, reason, createdAt);
    }

    private static long lastId(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT last_insert_rowid()");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    // ---------- 队列操作 ----------

    /** 启动对账/周期清扫：取走全部未投递记录（一次一批），由上层主线程逐条投递。 */
    public CompletableFuture<List<ItemRow>> takeUndeliveredBatch(int limit) {
        return queue.submit(conn -> {
            List<ItemRow> out = new ArrayList<>();
            for (int i = 0; i < limit; i++) {
                ItemRow row = takePending(conn);
                if (row == null) break;
                out.add(row);
            }
            return Result.success(out);
        }).thenApply(r -> r.ok ? r.value : List.<ItemRow>of());
    }

    /** 邮箱列表。 */
    public CompletableFuture<List<ItemRow>> mailOf(UUID owner) {
        return queue.submit(conn -> {
            List<ItemRow> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id, owner_uuid, item_bytes, item_name, quantity, reason, created_at "
                            + "FROM mail_items WHERE owner_uuid=? ORDER BY id")) {
                ps.setString(1, Ids.fmt(owner));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new ItemRow(rs.getLong(1), owner, rs.getBytes(3), rs.getString(4),
                                rs.getInt(5), rs.getString(6), rs.getLong(7)));
                    }
                }
            }
            return Result.success(out);
        }).thenApply(r -> r.ok ? r.value : List.<ItemRow>of());
    }

    /** 取走一条邮箱物品（先删记录后给物品，宁丢勿刷；上层给不完回邮箱）。 */
    public CompletableFuture<ItemRow> takeMail(UUID owner, long mailId, long now) {
        return queue.submit(conn -> {
            ItemRow row = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id, owner_uuid, item_bytes, item_name, quantity, reason, created_at "
                            + "FROM mail_items WHERE id=? AND owner_uuid=?")) {
                ps.setLong(1, mailId);
                ps.setString(2, Ids.fmt(owner));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        row = new ItemRow(rs.getLong(1), owner, rs.getBytes(3), rs.getString(4),
                                rs.getInt(5), rs.getString(6), rs.getLong(7));
                    }
                }
            }
            if (row == null) return Result.fail("mail.not-found");
            try (PreparedStatement del = conn.prepareStatement(
                    "DELETE FROM mail_items WHERE id=?")) {
                del.setLong(1, mailId);
                del.executeUpdate();
            }
            AuditLog.write(conn, now, Ids.fmt(owner),
                    AuditLog.MAIL_CLAIM, null, row.itemName(), "x" + row.quantity());
            return Result.success(row);
        }).thenApply(r -> r.ok ? r.value : null);
    }

    /** 取走全部邮箱物品（领取全部）。 */
    public CompletableFuture<List<ItemRow>> takeAllMail(UUID owner, long now) {
        return queue.submit(conn -> {
            List<ItemRow> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id, owner_uuid, item_bytes, item_name, quantity, reason, created_at "
                            + "FROM mail_items WHERE owner_uuid=? ORDER BY id")) {
                ps.setString(1, Ids.fmt(owner));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new ItemRow(rs.getLong(1), owner, rs.getBytes(3), rs.getString(4),
                                rs.getInt(5), rs.getString(6), rs.getLong(7)));
                    }
                }
            }
            if (!out.isEmpty()) {
                try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM mail_items WHERE owner_uuid=?")) {
                    del.setString(1, Ids.fmt(owner));
                    del.executeUpdate();
                }
                AuditLog.write(conn, now, Ids.fmt(owner),
                        AuditLog.MAIL_CLAIM, null, "ALL", "count=" + out.size());
            }
            return Result.success(out);
        }).thenApply(r -> r.ok ? r.value : List.<ItemRow>of());
    }

    /** 投递溢出回填：物品放回邮箱（满则托管）。由上层在主线程发放后调用。 */
    public CompletableFuture<Result<Void>> overflow(UUID owner, byte[] itemBytes, String itemName,
                                                   int quantity, String reason, long now) {
        return queue.submit(conn -> {
            toMailOrEscrow(conn, owner, itemBytes, itemName, quantity, reason, now,
                    rules.get().mailCapacity());
            return Result.success(null);
        }).thenApply(r -> null);
    }

    /** 托管回填清扫：所有托管物品中邮箱有空间的自动转入（§4.6）。返回处理人数。 */
    public CompletableFuture<Integer> escrowSweep(long now) {
        return queue.submit(conn -> {
            int capacity = rules.get().mailCapacity();
            int moved = 0;
            List<UUID> owners = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT DISTINCT owner_uuid FROM market_escrow")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) owners.add(Ids.parse(rs.getString(1)));
                }
            }
            for (UUID owner : owners) {
                while (mailCount(conn, owner) < capacity) {
                    ItemRow row = takeOneEscrow(conn, owner);
                    if (row == null) break;
                    mailInsert(conn, owner, row.itemBytes(), row.itemName(), row.quantity(),
                            row.reason(), now);
                    AuditLog.write(conn, now, "server",
                            AuditLog.ESCROW_RELEASE, null, Ids.fmt(owner),
                            row.reason() + " " + row.itemName() + " x" + row.quantity());
                    moved++;
                }
            }
            return Result.success(moved);
        }).thenApply(r -> r.ok ? r.value : 0);
    }

    private static ItemRow takeOneEscrow(Connection c, UUID owner) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, item_bytes, item_name, quantity, reason FROM market_escrow "
                        + "WHERE owner_uuid=? ORDER BY id LIMIT 1")) {
            ps.setString(1, Ids.fmt(owner));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                ItemRow row = new ItemRow(rs.getLong(1), owner, rs.getBytes(2), rs.getString(3),
                        rs.getInt(4), rs.getString(5), 0L);
                try (PreparedStatement del = c.prepareStatement(
                        "DELETE FROM market_escrow WHERE id=?")) {
                    del.setLong(1, row.id());
                    del.executeUpdate();
                }
                return row;
            }
        }
    }

    /** 登录提示用：未领取邮箱数量。 */
    public CompletableFuture<Integer> mailCountAsync(UUID owner) {
        return queue.submit(conn -> Result.success((long) mailCount(conn, owner)))
                .thenApply(r -> r.ok ? r.value.intValue() : 0);
    }
}
