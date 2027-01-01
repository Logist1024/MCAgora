package dev.mcagora.task;

import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.*;

class BackupScheduleTest {
    @Test void backupFailureRetriesAndSuccessDeduplicatesForTheLocalDay() {
        var schedule = new BackupSchedule();
        long now = TestEnv.millis("2026-12-20T04:00");
        var at = LocalTime.of(4, 0);
        assertFalse(schedule.due(now - 1, TestEnv.ZONE, at));
        assertTrue(schedule.due(now, TestEnv.ZONE, at));
        assertFalse(schedule.due(now + 60_000, TestEnv.ZONE, at));
        schedule.finish(false);
        assertTrue(schedule.due(now + 120_000, TestEnv.ZONE, at));
        schedule.finish(true);
        assertFalse(schedule.due(now + 180_000, TestEnv.ZONE, at));
        assertTrue(schedule.due(now + 86_400_000, TestEnv.ZONE, at));
    }
}
