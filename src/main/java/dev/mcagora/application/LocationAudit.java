package dev.mcagora.application;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** 仅内部调用；后续保护事件写入点和管理端分别提供记录范围、查询窗口和实时鉴权。 */
public final class LocationAudit {
    public enum Action { PLACE, BREAK, OPEN_CONTAINER, INTERACT, TRANSFER }
    public enum Outcome { ALLOWED, DENIED, REVIEW }
    public record Entry(UUID eventId, long time, UUID actor, WorldPoint point, Action action, Outcome outcome) {}

    private final WriteQueue queue;
    private final Clock clock;
    private final Set<Action> tracked;
    private final long windowMillis;
    private final Predicate<UUID> mayRead;

    /** 查询窗口不删除记录；鉴权在调用线程执行，不能从 HTTP 正文传入权限。 */
    public LocationAudit(WriteQueue queue, Clock clock, Set<Action> tracked, Duration window, Predicate<UUID> mayRead) {
        this.queue = queue;
        this.clock = clock;
        this.tracked = Set.copyOf(tracked);
        this.windowMillis = window.toMillis();
        if (windowMillis <= 0) throw new IllegalArgumentException("审计查询窗口必须为正");
        this.mayRead = mayRead;
    }

    public static void install(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE location_audit(
                      audit_id INTEGER PRIMARY KEY REFERENCES audit_log(id),
                      event_id TEXT NOT NULL UNIQUE,
                      world_uuid TEXT NOT NULL, cx INTEGER NOT NULL, cz INTEGER NOT NULL,
                      x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL
                    )
                    """);
            s.execute("CREATE INDEX idx_audit_location ON location_audit(world_uuid,cx,cz)");
        }
    }

    /** 与调用方业务写入共用事务；未开启记录的动作返回 false，写入失败向上传递并回滚。 */
    public boolean record(Connection c, Entry e) throws SQLException {
        if (!tracked.contains(e.action)) return false;
        if (c.getAutoCommit()) throw new SQLException("地点审计必须在事务内写入");
        var p = e.point;
        var chunk = p.chunk();
        AuditLog.write(c, e.time, Ids.fmt(e.actor), "AREA_" + e.action.name(), null,
                Ids.fmt(e.eventId), e.outcome.name());
        try (var ps = c.prepareStatement("""
                INSERT INTO location_audit(audit_id,event_id,world_uuid,cx,cz,x,y,z)
                VALUES(last_insert_rowid(),?,?,?,?,?,?,?)
                """)) {
            ps.setString(1, Ids.fmt(e.eventId));
            ps.setString(2, Ids.fmt(p.world()));
            ps.setInt(3, chunk.x());
            ps.setInt(4, chunk.z());
            ps.setInt(5, p.x());
            ps.setInt(6, p.y());
            ps.setInt(7, p.z());
            ps.executeUpdate();
        }
        return true;
    }

    /** [from, until) 内按玩家和/或世界区块查询，倒序最多 100 条。无权限或参数错误不返回空成功。 */
    public CompletableFuture<Result<List<Entry>>> query(UUID viewer, UUID actor, WorldPoint.Chunk chunk,
                                                       long from, long until, int limit) {
        if (viewer == null || !mayRead.test(viewer)) return CompletableFuture.completedFuture(Result.fail("error.no-permission"));
        if ((actor == null && chunk == null) || from >= until || limit < 1 || limit > 100) {
            return CompletableFuture.completedFuture(Result.fail("asset.invalid"));
        }
        return queue.submit(c -> {
            String sql = """
                    SELECT l.event_id,a.time,a.actor,l.world_uuid,l.x,l.y,l.z,a.action,a.detail
                    FROM location_audit l JOIN audit_log a ON a.id=l.audit_id
                    WHERE a.time>=? AND a.time<?
                    """ + (actor == null ? "" : " AND a.actor=?")
                    + (chunk == null ? "" : " AND l.world_uuid=? AND l.cx=? AND l.cz=?")
                    + " ORDER BY a.time DESC,a.id DESC LIMIT ?";
            try (var ps = c.prepareStatement(sql)) {
                ps.setLong(1, Math.max(from, Math.subtractExact(clock.millis(), windowMillis)));
                ps.setLong(2, until);
                int i = 3;
                if (actor != null) ps.setString(i++, Ids.fmt(actor));
                if (chunk != null) {
                    ps.setString(i++, Ids.fmt(chunk.world()));
                    ps.setInt(i++, chunk.x());
                    ps.setInt(i++, chunk.z());
                }
                ps.setInt(i, limit);
                List<Entry> entries = new ArrayList<>();
                try (var rows = ps.executeQuery()) {
                    while (rows.next()) {
                        var point = new WorldPoint(Ids.parse(rows.getString(4)), rows.getInt(5), rows.getInt(6), rows.getInt(7));
                        entries.add(new Entry(Ids.parse(rows.getString(1)), rows.getLong(2), Ids.parse(rows.getString(3)), point,
                                Action.valueOf(rows.getString(8).substring("AREA_".length())), Outcome.valueOf(rows.getString(9))));
                    }
                }
                return Result.success(List.copyOf(entries));
            }
        });
    }
}
