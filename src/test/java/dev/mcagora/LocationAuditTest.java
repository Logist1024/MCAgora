package dev.mcagora;

import dev.mcagora.application.LocationAudit;
import dev.mcagora.application.LocationAudit.Action;
import dev.mcagora.application.LocationAudit.Entry;
import dev.mcagora.application.LocationAudit.Outcome;
import dev.mcagora.application.WorldPoint;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static dev.mcagora.support.TestEnv.awaitOk;
import static dev.mcagora.support.TestEnv.uuid;
import static org.junit.jupiter.api.Assertions.*;

class LocationAuditTest {
    @Test void queryRespectsWorldPlayerTimeRangeAndRollback() throws Exception {
        try (var env = TestEnv.create()) {
            var admin = uuid(1);
            var player = uuid(2);
            var point = new WorldPoint(uuid(3), -17, 70, 31);
            var other = new WorldPoint(uuid(4), -17, 70, 31);
            assertEquals(-2, point.chunk().x());
            assertEquals(1, point.chunk().z());
            var log = new LocationAudit(env.queue, Clock.fixed(Instant.ofEpochMilli(1000), TestEnv.ZONE),
                    Set.of(Action.BREAK), Duration.ofMillis(500), admin::equals);
            var allowed = new Entry(uuid(5), 500, player, point, Action.BREAK, Outcome.ALLOWED);
            var denied = new Entry(uuid(6), 501, player, other, Action.BREAK, Outcome.DENIED);
            var earlier = new Entry(uuid(7), 499, player, point, Action.BREAK, Outcome.REVIEW);
            var ignored = new Entry(uuid(8), 510, player, point, Action.PLACE, Outcome.ALLOWED);
            assertFalse(env.queue.submitTx(c -> {
                log.record(c, allowed);
                return Result.fail("error.internal");
            }).get().ok);
            assertTrue(awaitOk(log.query(admin, player, null, 0, 999, 10)).value.isEmpty());
            var written = awaitOk(env.queue.submitTx(c -> Result.success(List.of(log.record(c, allowed),
                    log.record(c, denied), log.record(c, earlier), log.record(c, ignored)))));
            assertEquals(List.of(true, true, true, false), written.value);
            assertEquals("error.no-permission", log.query(player, player, null, 0, 999, 10).get().code);
            assertFalse(log.query(admin, null, null, 0, 999, 10).get().ok);
            assertFalse(log.query(admin, player, null, 0, 999, 101).get().ok);
            assertEquals(List.of(allowed), awaitOk(log.query(admin, null, point.chunk(), 0, 999, 10)).value);
            assertEquals(List.of(allowed), awaitOk(log.query(admin, player, null, 0, 501, 10)).value);
            assertEquals(List.of(denied, allowed), awaitOk(log.query(admin, player, null, 0, 999, 10)).value);
            assertEquals(List.of(denied), awaitOk(log.query(admin, player, null, 0, 999, 1)).value);
            assertTrue(awaitOk(log.query(admin, admin, point.chunk(), 0, 999, 10)).value.isEmpty());
            assertEquals(3, awaitOk(env.queue.submit(c -> {
                try (var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM audit_log WHERE action='AREA_BREAK'")) {
                    rs.next();
                    return Result.success(rs.getInt(1));
                }
            })).value, "窗口外记录不物理删除；回滚不留下孤立审计");
        }
    }

    @Test void relocationChangesOnlyPickupPointAndCannotMoveTheSameRecordTwice() {
        var point = new WorldPoint(uuid(3), 10, 70, 10);
        var town = new WorldPoint(uuid(4), 0, 72, 0);
        var source = new WorldPoint.Recovery(uuid(1), uuid(2), point, 5, 86_400_000L, 15);
        var moved = source.relocate(point.world(), town);
        assertEquals(new WorldPoint.Recovery(uuid(1), uuid(2), town, 5, 86_400_000L, 15), moved);
        assertThrows(IllegalStateException.class, () -> moved.relocate(point.world(), town));
        assertThrows(IllegalStateException.class, () -> source.relocate(uuid(5), town));
    }
}
