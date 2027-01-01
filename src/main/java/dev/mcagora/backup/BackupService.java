package dev.mcagora.backup;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.config.RuntimeFiles;
import dev.mcagora.db.Database;
import dev.mcagora.util.Result;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * §11.8 备份：队列线程内先 WAL checkpoint（TRUNCATE）再拷贝主库文件，
 * 保留最近 N 份。仅覆盖数据库；恢复演练必须在独立副本核账。
 */
public final class BackupService {

    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private final McAgoraPlugin plugin;

    public BackupService(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    public void runNow() {
        runAt(System.currentTimeMillis());
    }

    public CompletableFuture<Result<Path>> runAt(long now) {
        var config = plugin.config();
        return plugin.queue().submit(conn -> Result.success(snapshot(plugin.db(), config.dbFile(),
                config.backupKeep(), now, config.timezone()))).whenComplete((r, t) -> {
            if (t != null || r == null || !r.ok) {
                plugin.getLogger().severe("[backup] 备份未完成，请检查存储和数据库状态");
                return;
            }
            plugin.getLogger().info("[backup] 备份完成：" + r.value.getFileName());
        });
    }

    static Path snapshot(Database db, Path dbFile, int keep, long now, ZoneId zone)
            throws IOException, SQLException {
        if (keep < 1) throw new IllegalArgumentException("backup.keep 必须为正");
        Path backups = RuntimeFiles.child(dbFile.getParent(), "backups");
        Files.createDirectories(backups);
        db.checkpointTruncate();
        String stamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone).format(STAMP);
        Path target = backups.resolve("mcagora-" + stamp + ".db");
        Path temp = Files.createTempFile(backups, ".mcagora-", ".part");
        try {
            try (var out = Files.newOutputStream(temp)) { Files.copy(dbFile, out); }
            Files.move(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
        // 只轮换本程序命名的备份；保留新副本，即使系统时间回拨。
        try (Stream<Path> list = Files.list(backups)) {
            List<Path> old = list.filter(p -> !target.equals(p) && Files.isRegularFile(p)
                            && !Files.isSymbolicLink(p)
                            && p.getFileName().toString().matches("mcagora-[0-9]{8}-[0-9]{6}(?:-[0-9]{3})?\\.db"))
                    .sorted(Comparator.naturalOrder()).toList();
            for (int i = 0; i < old.size() + 1 - keep; i++) Files.deleteIfExists(old.get(i));
        }
        return target;
    }
}
