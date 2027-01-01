package dev.mcagora.shop;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.shop.TradeService.*;
import dev.mcagora.util.Ids;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** 交易凭证不是库存。只有 APPLYING 可以进入自动结算；REVIEW 只允许有证据的人工核销。 */
public final class TradeStore {
    private TradeStore() {}

    public static void install(Connection c) throws SQLException {
        try (var st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE trade_ops(
                        owner TEXT NOT NULL, op_id TEXT NOT NULL, kind TEXT NOT NULL,
                        slot INTEGER NOT NULL, original_count INTEGER NOT NULL,
                        item_bytes BLOB NOT NULL, item_name TEXT NOT NULL,
                        quantity INTEGER NOT NULL CHECK(quantity>0), unit_cents INTEGER NOT NULL CHECK(unit_cents>0),
                        state TEXT NOT NULL CHECK(state IN ('APPLYING','DONE','REJECTED','RETURNED','REVIEW')),
                        reference INTEGER NOT NULL DEFAULT 0, balance INTEGER NOT NULL DEFAULT 0,
                        removed INTEGER, error TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                        PRIMARY KEY(owner,op_id), CHECK(removed BETWEEN 0 AND quantity))
                    """);
            st.execute("CREATE INDEX idx_trade_ops_state ON trade_ops(state)");
            st.execute("CREATE INDEX idx_trade_ops_owner ON trade_ops(owner,updated_at)");
            // 同一商店入口（含特殊目录）的操作号不得跨商品重复使用。
            st.execute("""
                    CREATE TRIGGER trade_no_special BEFORE INSERT ON trade_ops
                    WHEN EXISTS(SELECT 1 FROM special_receipts WHERE owner=NEW.owner AND op_id=NEW.op_id)
                    BEGIN SELECT RAISE(ABORT,'trade operation conflict'); END""");
            st.execute("""
                    CREATE TRIGGER special_no_trade BEFORE INSERT ON special_receipts
                    WHEN EXISTS(SELECT 1 FROM trade_ops WHERE owner=NEW.owner AND op_id=NEW.op_id)
                    BEGIN SELECT RAISE(ABORT,'trade operation conflict'); END""");
        }
    }

    static void insert(Connection c, Order order, long now) throws SQLException {
        try (var p = c.prepareStatement("""
                INSERT INTO trade_ops(owner,op_id,kind,slot,original_count,item_bytes,item_name,quantity,
                                      unit_cents,state,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,'APPLYING',?,?)""")) {
            p.setString(1, Ids.fmt(order.owner()));
            p.setString(2, order.id().toString());
            p.setString(3, order.kind().name());
            p.setInt(4, order.item().slot());
            p.setInt(5, order.item().amount());
            p.setBytes(6, order.item().bytes());
            p.setString(7, order.item().name());
            p.setInt(8, order.quantity());
            p.setLong(9, order.unitCents());
            p.setLong(10, now);
            p.setLong(11, now);
            if (p.executeUpdate() != 1) throw new SQLException("交易凭证未写入");
        }
    }

    record Stored(Order order, Receipt receipt) {}

    static Stored read(Connection c, UUID owner, UUID id) throws SQLException {
        try (var p = c.prepareStatement("SELECT * FROM trade_ops WHERE owner=? AND op_id=?")) {
            p.setString(1, Ids.fmt(owner));
            p.setString(2, id.toString());
            try (var r = p.executeQuery()) {
                if (!r.next()) return null;
                var item = new Selection(r.getInt("slot"), r.getInt("original_count"),
                        r.getBytes("item_bytes"), r.getString("item_name"));
                var order = new Order(owner, id, Kind.valueOf(r.getString("kind")), item,
                        r.getInt("quantity"), r.getLong("unit_cents"), false);
                return new Stored(order, new Receipt(id, order.kind(), State.valueOf(r.getString("state")),
                        order.quantity(), order.total(), r.getLong("reference"), r.getLong("balance"),
                        r.getObject("removed") == null ? null : r.getInt("removed"), r.getString("error")));
            }
        }
    }

    static Receipt transition(Connection c, Order order, State from, State to, long reference,
                              long balance, Integer removed, String error, long now) throws SQLException {
        try (var p = c.prepareStatement("""
                UPDATE trade_ops SET state=?,reference=?,balance=?,removed=?,error=?,updated_at=?
                WHERE owner=? AND op_id=? AND state=?""")) {
            p.setString(1, to.name());
            p.setLong(2, reference);
            p.setLong(3, balance);
            p.setObject(4, removed);
            p.setString(5, error);
            p.setLong(6, now);
            p.setString(7, Ids.fmt(order.owner()));
            p.setString(8, order.id().toString());
            p.setString(9, from.name());
            if (p.executeUpdate() != 1) throw new SQLException("交易状态已变化");
        }
        AuditLog.write(c, now, Ids.fmt(order.owner()), "TRADE_" + to, null,
                order.id().toString(), order.kind() + " ref=" + reference + " removed=" + removed);
        return new Receipt(order.id(), order.kind(), to, order.quantity(), order.total(), reference,
                balance, removed, error);
    }

    static int recover(Connection c, long now) throws SQLException {
        try (var p = c.prepareStatement("""
                INSERT INTO audit_log(time,actor,action,target,detail)
                SELECT ?,owner,'TRADE_REVIEW',op_id,'restart ' || kind FROM trade_ops WHERE state='APPLYING'""")) {
            p.setLong(1, now);
            p.executeUpdate();
        }
        try (var p = c.prepareStatement("""
                UPDATE trade_ops SET state='REVIEW',updated_at=?,error='asset.review'
                WHERE state='APPLYING'""")) {
            p.setLong(1, now);
            return p.executeUpdate();
        }
    }
}
