package dev.mcagora.task;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

/** 只在收到成功结果后标为已备份；失败后下一次分钟检查可重试。 */
final class BackupSchedule {
    private LocalDate pending;
    private LocalDate completed;

    synchronized boolean due(long now, ZoneId zone, LocalTime time) {
        var dateTime = Instant.ofEpochMilli(now).atZone(zone);
        if (pending != null || dateTime.toLocalTime().isBefore(time)
                || dateTime.toLocalDate().equals(completed)) return false;
        pending = dateTime.toLocalDate();
        return true;
    }

    synchronized void finish(boolean success) {
        if (success) completed = pending;
        pending = null;
    }
}
