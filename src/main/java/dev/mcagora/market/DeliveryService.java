package dev.mcagora.market;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** 单写队列持有物品，平台只接收已提交的投递任务，绝不从超时推断背包结果。 */
public final class DeliveryService {
    public static final String REASON_SHOP = "SHOP";
    public static final String REASON_MARKET_PURCHASE = "MARKET_PURCHASE";
    public static final String REASON_MARKET_RETURN = "MARKET_RETURN";

    public record ItemRow(long id, UUID owner, byte[] itemBytes, String itemName,
                          int quantity, String reason, long createdAt) {
        public ItemRow { itemBytes = itemBytes.clone(); }
        @Override public byte[] itemBytes() { return itemBytes.clone(); }
    }
    /** REVIEW 的 given 仅为已确认下界，remaining 不是自动重发授权。 */
    public record Receipt(String operationId, String source, long sourceId, String state,
                          int quantity, int given, int remaining, long updatedAt) {}

    /** 主线程解码一次，随后每次尝试给一个单位；离线或背包满返回 false，不确定则抛错。 */
    public interface Inventory {
        java.util.function.BooleanSupplier prepare(ItemRow row);
    }
    private record Assignment(String op, ItemRow row) {}
    private record Outcome(int given, boolean uncertain) {}

    private final WriteQueue queue;
    private final Supplier<MarketRules> rules;
    private final LongSupplier clock;

    public DeliveryService(Database db, WriteQueue queue, Supplier<MarketRules> rules) {
        this(queue, rules, System::currentTimeMillis);
    }

    public DeliveryService(WriteQueue queue, Supplier<MarketRules> rules, LongSupplier clock) {
        this.queue = queue;
        this.rules = rules;
        this.clock = clock;
    }

    public static void install(Connection c) throws SQLException { DeliveryJournal.install(c); }

    /** 与扣款同事务；必须在写审计之前取得真实的投递编号。 */
    public static long enqueue(Connection c, UUID target, byte[] itemBytes, String itemName,
                               int quantity, String reason, long now) throws SQLException {
        return insert(c, "pending_deliveries", target, itemBytes, itemName, quantity, reason, now,
                AuditLog.DELIVER_PENDING);
    }

    public static void mailInsert(Connection c, UUID owner, byte[] itemBytes, String itemName,
                                  int quantity, String reason, long now) throws SQLException {
        insert(c, "mail_items", owner, itemBytes, itemName, quantity, reason, now, AuditLog.MAIL_IN);
    }

    public static void escrowInsert(Connection c, UUID owner, byte[] itemBytes, String itemName,
                                    int quantity, String reason, long now) throws SQLException {
        insert(c, "market_escrow", owner, itemBytes, itemName, quantity, reason, now, AuditLog.ESCROW_HOLD);
    }

    private static long insert(Connection c, String table, UUID owner, byte[] bytes, String name,
                               int qty, String reason, long now, String action) throws SQLException {
        if (qty < 1 || bytes == null || bytes.length == 0) throw new SQLException("物品数量或模板无效");
        String column = table.equals("pending_deliveries") ? "target_uuid" : "owner_uuid";
        try (var ps = c.prepareStatement("INSERT INTO " + table + "(" + column
                + ",item_bytes,item_name,quantity,reason,created_at) VALUES(?,?,?,?,?,?) RETURNING id")) {
            ps.setString(1, Ids.fmt(owner));
            ps.setBytes(2, bytes);
            ps.setString(3, name);
            ps.setInt(4, qty);
            ps.setString(5, reason);
            ps.setLong(6, now);
            long id;
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) throw new SQLException("无法写入物品记录");
                id = rs.getLong(1);
            }
            AuditLog.write(c, now, "server", action, null, Ids.fmt(owner),
                    table + ":" + id + " " + reason + " x" + qty);
            return id;
        }
    }

    public static String toMailOrEscrow(Connection c, UUID owner, byte[] itemBytes, String itemName,
                                       int quantity, String reason, long now, int mailCapacity) throws SQLException {
        boolean mail = mailCount(c, owner) < mailCapacity;
        String table = mail ? "mail_items" : "market_escrow";
        long id = insert(c, table, owner, itemBytes, itemName, quantity, reason, now,
                mail ? AuditLog.MAIL_IN : AuditLog.ESCROW_HOLD);
        return table + ":" + id;
    }

    public static int mailCount(Connection c, UUID owner) throws SQLException {
        try (var ps = c.prepareStatement("SELECT COUNT(*) FROM mail_items WHERE owner_uuid=?")) {
            ps.setString(1, Ids.fmt(owner));
            try (var rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : 0; }
        }
    }

    public static boolean hasEscrow(Connection c, UUID owner) throws SQLException {
        try (var ps = c.prepareStatement("SELECT 1 FROM market_escrow WHERE owner_uuid=? LIMIT 1")) {
            ps.setString(1, Ids.fmt(owner));
            try (var rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private static List<ItemRow> rows(Connection c, UUID owner, Long mailId, int limit) throws SQLException {
        String sql = owner == null
                ? "SELECT id,target_uuid,item_bytes,item_name,quantity,reason,created_at FROM pending_deliveries WHERE delivered=0 ORDER BY id LIMIT ?"
                : "SELECT id,owner_uuid,item_bytes,item_name,quantity,reason,created_at FROM mail_items WHERE owner_uuid=?"
                    + (mailId == null ? "" : " AND id=?") + " ORDER BY id";
        try (var ps = c.prepareStatement(sql)) {
            if (owner == null) ps.setInt(1, limit);
            else ps.setString(1, Ids.fmt(owner));
            if (mailId != null) ps.setLong(2, mailId);
            try (var rs = ps.executeQuery()) {
                List<ItemRow> out = new ArrayList<>();
                while (rs.next()) out.add(new ItemRow(rs.getLong(1), Ids.parse(rs.getString(2)),
                        rs.getBytes(3), rs.getString(4), rs.getInt(5), rs.getString(6), rs.getLong(7)));
                return out;
            }
        }
    }

    private static <T> T checked(Result<T> result) {
        if (!result.ok) throw new IllegalStateException(result.code);
        return result.value;
    }

    /** 兼容库存与成交测试的只读快照；真正的出库只允许通过 pump。 */
    public CompletableFuture<List<ItemRow>> takeUndeliveredBatch(int limit) {
        return queue.submit(c -> Result.success(rows(c, null, null, limit))).thenApply(DeliveryService::checked);
    }

    public CompletableFuture<List<ItemRow>> mailOf(UUID owner) {
        java.util.Objects.requireNonNull(owner);
        return queue.submit(c -> Result.success(rows(c, owner, null, 0))).thenApply(DeliveryService::checked);
    }

    public CompletableFuture<Integer> mailCountAsync(UUID owner) {
        return queue.submit(c -> Result.success(mailCount(c, owner))).thenApply(DeliveryService::checked);
    }

    public CompletableFuture<Result<List<Receipt>>> receipts(UUID owner, String operationId) {
        return queue.submit(c -> Result.success(DeliveryJournal.query(c, owner, operationId)));
    }

    /** 只在启动门禁内调用，未开始的待投递仍由正常 pump 处理。 */
    public CompletableFuture<Result<Integer>> recover(long now) {
        return queue.submitTx(c -> Result.success(DeliveryJournal.recover(c, now)));
    }

    /** null 编号表示显式全领。重复的请求只能读凭证，不能重新调度背包操作。 */
    public CompletableFuture<Result<List<Receipt>>> claim(UUID owner, Long mailId, UUID requestId,
                                                          long now, Executor main, Inventory inventory) {
        if (owner == null || requestId == null || (mailId != null && mailId <= 0)) {
            return CompletableFuture.completedFuture(Result.fail("mail.usage"));
        }
        String op = requestId.toString();
        return queue.<List<Assignment>>submitTx(c -> {
            Boolean prior = DeliveryJournal.matches(c, owner, op, mailId);
            if (prior != null) return prior ? Result.success(List.of()) : Result.fail("mail.conflict");
            var items = rows(c, owner, mailId, 0);
            if (items.isEmpty()) return Result.fail(mailId == null ? "mail.empty" : "mail.not-found");
            var jobs = new ArrayList<Assignment>();
            for (var row : items) {
                DeliveryJournal.reserve(c, row, false, op, mailId == null, now);
                jobs.add(new Assignment(op, row));
            }
            return Result.success(jobs);
        }).thenCompose(reserved -> {
            if (!reserved.ok) return CompletableFuture.completedFuture(Result.<List<Receipt>>fail(reserved.code));
            if (reserved.value.isEmpty()) return receipts(owner, op);
            return execute(reserved.value, main, inventory);
        }).copy(); // 调用方取消或超时不能取消收尾
    }

    public CompletableFuture<Result<List<Receipt>>> pump(int limit, Executor main, Inventory inventory) {
        if (limit <= 0) return CompletableFuture.completedFuture(Result.fail("error.internal"));
        return queue.<List<Assignment>>submitTx(c -> {
            var jobs = new ArrayList<Assignment>();
            long now = clock.getAsLong();
            for (var row : rows(c, null, null, limit)) {
                String op = DeliveryJournal.pendingId(row.id());
                DeliveryJournal.reserve(c, row, true, op, false, now);
                jobs.add(new Assignment(op, row));
            }
            return Result.success(jobs);
        }).thenCompose(reserved -> reserved.ok ? execute(reserved.value, main, inventory)
                : CompletableFuture.completedFuture(Result.<List<Receipt>>fail(reserved.code))).copy();
    }

    private CompletableFuture<Result<List<Receipt>>> execute(List<Assignment> jobs, Executor main, Inventory inventory) {
        List<CompletableFuture<Result<Receipt>>> results = new ArrayList<>();
        for (var job : jobs) {
            var result = new CompletableFuture<Outcome>();
            results.add(result.thenCompose(outcome -> finish(job, outcome)));
            try {
                main.execute(() -> {
                    int given = 0;
                    try {
                        var addOne = inventory.prepare(job.row());
                        while (given < job.row().quantity() && addOne.getAsBoolean()) given++;
                        result.complete(new Outcome(given, false));
                    } catch (RuntimeException e) {
                        // 抛错的那一次可能已经改包，已确认的前缀也不能重复发放。
                        result.complete(new Outcome(given, true));
                    }
                });
            } catch (RuntimeException e) {
                result.complete(new Outcome(0, true));
            }
        }
        return CompletableFuture.allOf(results.toArray(CompletableFuture[]::new)).thenApply(ignored -> {
            List<Receipt> out = new ArrayList<>();
            for (var result : results) {
                var receipt = result.join();
                if (!receipt.ok) return Result.<List<Receipt>>fail(receipt.code, receipt.args);
                out.add(receipt.value);
            }
            return Result.success(List.copyOf(out));
        });
    }

    private CompletableFuture<Result<Receipt>> finish(Assignment job, Outcome outcome) {
        return queue.submitTx(c -> settle(c, job, outcome, null, "", clock.getAsLong())).thenCompose(result -> {
            if (result.ok) return CompletableFuture.completedFuture(result);
            // 背包不可回滚。回填或审计失败，另一个事务只隔离，不再触碰背包和收件箱。
            return queue.submitTx(c -> settle(c, job, new Outcome(outcome.given(), true),
                    null, "settlement failed", clock.getAsLong()));
        });
    }

    /** 内部恢复边界：须在核实实际存档、操作者与原因后调用，不向玩家/HTTP 开放。 */
    public CompletableFuture<Result<Receipt>> resolveReview(UUID owner, String op, long sourceId, int verifiedGiven,
                                                            UUID reviewer, String note, long now) {
        if (reviewer == null || note == null || note.isBlank() || note.length() > 256) {
            return CompletableFuture.completedFuture(Result.fail("mail.usage"));
        }
        return queue.submitTx(c -> {
            var row = DeliveryJournal.reviewedItem(c, owner, op, sourceId);
            if (row == null) return Result.fail("mail.not-found");
            if (verifiedGiven < 0 || verifiedGiven > row.quantity()) return Result.fail("mail.usage");
            return settle(c, new Assignment(op, row), new Outcome(verifiedGiven, false), Ids.fmt(reviewer), note, now);
        });
    }

    private Result<Receipt> settle(Connection c, Assignment job, Outcome outcome,
                                   String reviewer, String note, long now) throws SQLException {
        var row = job.row();
        int remaining = row.quantity() - outcome.given();
        String state = outcome.uncertain() ? "REVIEW" : remaining == 0 ? "DONE"
                : mailCount(c, row.owner()) < rules.get().mailCapacity() ? "MAILED" : "ESCROW";
        // 去向和凭证同事务，状态条件不再匹配时，刚写入的回填与审计一并回滚。
        if (state.equals("MAILED") || state.equals("ESCROW")) {
            boolean mail = state.equals("MAILED");
            long destination = insert(c, mail ? "mail_items" : "market_escrow", row.owner(), row.itemBytes(),
                    row.itemName(), remaining, row.reason(), now, mail ? AuditLog.MAIL_IN : AuditLog.ESCROW_HOLD);
            note = "destination=" + destination + " " + note;
        }
        if (!DeliveryJournal.transition(c, row, job.op(), outcome.given(), state, reviewer, note, now)) {
            return Result.fail("mail.conflict");
        }
        return Result.success(new Receipt(job.op(), job.op().startsWith("pending:") ? "PENDING" : "MAIL",
                row.id(), state, row.quantity(), outcome.given(), remaining, now));
    }

    /** 删除托管、写入邮件和两份审计必须同成同败。 */
    public CompletableFuture<Integer> escrowSweep(long now) {
        return queue.submitTx(c -> {
            int capacity = rules.get().mailCapacity();
            int moved = 0;
            List<UUID> owners = new ArrayList<>();
            try (var ps = c.prepareStatement("SELECT DISTINCT owner_uuid FROM market_escrow");
                 var rs = ps.executeQuery()) {
                while (rs.next()) owners.add(Ids.parse(rs.getString(1)));
            }
            for (UUID owner : owners) {
                int free = capacity - mailCount(c, owner);
                if (free <= 0) continue;
                var items = new ArrayList<ItemRow>();
                try (var ps = c.prepareStatement("""
                        SELECT id,item_bytes,item_name,quantity,reason,created_at FROM market_escrow
                        WHERE owner_uuid=? ORDER BY id LIMIT ?
                        """)) {
                    ps.setString(1, Ids.fmt(owner));
                    ps.setInt(2, free);
                    try (var rs = ps.executeQuery()) {
                        while (rs.next()) items.add(new ItemRow(rs.getLong(1), owner, rs.getBytes(2),
                                rs.getString(3), rs.getInt(4), rs.getString(5), rs.getLong(6)));
                    }
                }
                for (var row : items) {
                    try (var del = c.prepareStatement("DELETE FROM market_escrow WHERE id=?")) {
                        del.setLong(1, row.id());
                        if (del.executeUpdate() != 1) throw new SQLException("托管记录已变化");
                    }
                    long destination = insert(c, "mail_items", owner, row.itemBytes(), row.itemName(),
                            row.quantity(), row.reason(), now, AuditLog.MAIL_IN);
                    AuditLog.write(c, now, "server", AuditLog.ESCROW_RELEASE, null,
                            Ids.fmt(owner), "escrow:" + row.id() + " mail:" + destination + " x" + row.quantity());
                    moved++;
                }
            }
            return Result.success(moved);
        }).thenApply(DeliveryService::checked);
    }
}
