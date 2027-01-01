package dev.mcagora.market;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.market.DeliveryService.ItemRow;
import dev.mcagora.market.DeliveryService.Receipt;
import dev.mcagora.util.Ids;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 跨背包步骤的凭证。写入操作均由调用方包在单写队列事务中。 */
final class DeliveryJournal {
    private DeliveryJournal() {}

    static void install(Connection c) throws SQLException {
        try (var st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE delivery_receipts(
                      source TEXT NOT NULL CHECK(source IN ('MAIL','PENDING')),
                      source_id INTEGER NOT NULL,
                      owner_uuid TEXT NOT NULL,
                      operation_id TEXT NOT NULL,
                      claim_all INTEGER NOT NULL CHECK(claim_all IN (0,1)),
                      item_bytes BLOB NOT NULL, item_name TEXT NOT NULL, reason TEXT NOT NULL,
                      quantity INTEGER NOT NULL CHECK(quantity > 0),
                      given INTEGER NOT NULL DEFAULT 0 CHECK(given BETWEEN 0 AND quantity),
                      state TEXT NOT NULL CHECK(state IN ('APPLYING','DONE','MAILED','ESCROW','REVIEW')),
                      created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                      PRIMARY KEY(source,source_id))
                    """);
            st.execute("CREATE INDEX idx_delivery_request ON delivery_receipts(owner_uuid,operation_id)");
            st.execute("CREATE INDEX idx_delivery_history ON delivery_receipts(owner_uuid,updated_at)");
            st.execute("CREATE INDEX idx_pending_owner ON pending_deliveries(target_uuid,created_at)");
        }
    }

    static String pendingId(long id) { return "pending:" + id; }

    /** null 表示新请求。相同请求号不能换成另一个邮件编号或由单领变全领。 */
    static Boolean matches(Connection c, UUID owner, String op, Long id) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT claim_all,source_id FROM delivery_receipts
                WHERE owner_uuid=? AND operation_id=? LIMIT 1
                """)) {
            ps.setString(1, Ids.fmt(owner));
            ps.setString(2, op);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return rs.getBoolean(1) ? id == null : id != null && id == rs.getLong(2);
            }
        }
    }

    static void reserve(Connection c, ItemRow row, boolean pending, String op, boolean all, long now)
            throws SQLException {
        try (var ps = c.prepareStatement("""
                INSERT INTO delivery_receipts(source,source_id,owner_uuid,operation_id,claim_all,
                    item_bytes,item_name,reason,quantity,state,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,'APPLYING',?,?)
                """)) {
            ps.setString(1, pending ? "PENDING" : "MAIL");
            ps.setLong(2, row.id());
            ps.setString(3, Ids.fmt(row.owner()));
            ps.setString(4, op);
            ps.setBoolean(5, all);
            ps.setBytes(6, row.itemBytes());
            ps.setString(7, row.itemName());
            ps.setString(8, row.reason());
            ps.setInt(9, row.quantity());
            ps.setLong(10, row.createdAt());
            ps.setLong(11, now);
            if (ps.executeUpdate() != 1) throw new SQLException("投递凭证创建失败");
        }
        String delete = pending ? "DELETE FROM pending_deliveries WHERE id=? AND target_uuid=? AND delivered=0"
                : "DELETE FROM mail_items WHERE id=? AND owner_uuid=?";
        try (var ps = c.prepareStatement(delete)) {
            ps.setLong(1, row.id());
            ps.setString(2, Ids.fmt(row.owner()));
            if (ps.executeUpdate() != 1) throw new SQLException("投递来源已变化");
        }
        AuditLog.write(c, now, Ids.fmt(row.owner()), pending ? "DELIVERY_START" : AuditLog.MAIL_CLAIM,
                null, op, "source=" + row.id() + " qty=" + row.quantity() + " APPLYING");
    }

    static List<Receipt> query(Connection c, UUID owner, String op) throws SQLException {
        // 操作号查询不截断全领；无操作号时只列最近 50 条，不向客户端返回物品字节。
        String sql = """
                SELECT operation_id,source,source_id,state,quantity,given,updated_at
                FROM delivery_receipts WHERE owner_uuid=?
                """ + (op == null ? "" : " AND operation_id=?") + """
                 UNION ALL SELECT 'pending:'||id,'PENDING',id,'QUEUED',quantity,0,created_at
                 FROM pending_deliveries WHERE delivered=0 AND target_uuid=?
                """ + (op == null ? "" : " AND 'pending:'||id=?")
                + " ORDER BY 7 DESC,3 DESC" + (op == null ? " LIMIT 50" : "");
        try (var ps = c.prepareStatement(sql)) {
            int index = 1;
            ps.setString(index++, Ids.fmt(owner));
            if (op != null) ps.setString(index++, op);
            ps.setString(index++, Ids.fmt(owner));
            if (op != null) ps.setString(index, op);
            List<Receipt> result = new ArrayList<>();
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    int total = rs.getInt(5), given = rs.getInt(6);
                    result.add(new Receipt(rs.getString(1), rs.getString(2), rs.getLong(3),
                            rs.getString(4), total, given, total - given, rs.getLong(7)));
                }
            }
            return List.copyOf(result);
        }
    }

    static ItemRow reviewedItem(Connection c, UUID owner, String op, long sourceId) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT item_bytes,item_name,quantity,reason,created_at FROM delivery_receipts
                WHERE owner_uuid=? AND operation_id=? AND source_id=? AND state='REVIEW'
                """)) {
            ps.setString(1, Ids.fmt(owner));
            ps.setString(2, op);
            ps.setLong(3, sourceId);
            try (var rs = ps.executeQuery()) {
                return !rs.next() ? null : new ItemRow(sourceId, owner, rs.getBytes(1), rs.getString(2),
                        rs.getInt(3), rs.getString(4), rs.getLong(5));
            }
        }
    }

    /** 仅对应的未完成状态能结算一次。核对不能减少已确认的实发量。 */
    static boolean transition(Connection c, ItemRow row, String op, int given, String state,
                              String reviewer, String note, long now) throws SQLException {
        try (var ps = c.prepareStatement("""
                UPDATE delivery_receipts SET state=?,given=?,updated_at=?
                WHERE owner_uuid=? AND operation_id=? AND source_id=? AND state=? AND given<=?
                """)) {
            ps.setString(1, state);
            ps.setInt(2, given);
            ps.setLong(3, now);
            ps.setString(4, Ids.fmt(row.owner()));
            ps.setString(5, op);
            ps.setLong(6, row.id());
            ps.setString(7, reviewer == null ? "APPLYING" : "REVIEW");
            ps.setInt(8, given);
            if (ps.executeUpdate() != 1) return false;
        }
        AuditLog.write(c, now, reviewer == null ? "server" : reviewer,
                reviewer == null ? "DELIVERY_" + state : "DELIVERY_RESOLVE", null, op,
                "source=" + row.id() + " given=" + given + "/" + row.quantity() + " " + state + " " + note);
        return true;
    }

    static int recover(Connection c, long now) throws SQLException {
        try (var ps = c.prepareStatement("""
                INSERT INTO audit_log(time, actor, action, target, detail)
                SELECT ?, 'server', 'DELIVERY_REVIEW', operation_id, 'restart source='||source_id
                FROM delivery_receipts WHERE state='APPLYING'
                """)) {
            ps.setLong(1, now);
            ps.executeUpdate();
        }
        try (var ps = c.prepareStatement(
                "UPDATE delivery_receipts SET state='REVIEW',updated_at=? WHERE state='APPLYING'")) {
            ps.setLong(1, now);
            return ps.executeUpdate();
        }
    }
}
