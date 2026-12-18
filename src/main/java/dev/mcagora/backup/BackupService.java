package dev.mcagora.backup;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.util.Result;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * §11.8 备份：队列线程内先 WAL checkpoint（TRUNCATE）再拷贝主库文件，
 * 保留最近 N 份。恢复演练步骤见验收文档（停服 → 覆盖 .db → 起服校验）。
 */
public final class BackupService {

    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final McAgoraPlugin plugin;

    public BackupService(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    public void runNow() {
        plugin.queue().submit(conn -> {
            Path dbFile = plugin.config().dbFile();
            Path backups = dbFile.getParent().resolve("backups");
            Files.createDirectories(backups);

            // 1) checkpoint：把 WAL 合并进主库并截断 -wal 文件，保证拷贝一致性
            plugin.db().checkpointTruncate();

            // 2) 拷贝主库
            String name = "mcagora-" + LocalDateTime.now().format(STAMP) + ".db";
            Files.copy(dbFile, backups.resolve(name), StandardCopyOption.REPLACE_EXISTING);

            // 3) 清理：仅保留最近 keep 份
            int keep = plugin.config().backupKeep();
            try (Stream<Path> list = Files.list(backups)) {
                List<Path> all = list.filter(p -> p.getFileName().toString().startsWith("mcagora-"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .toList();
                int excess = all.size() - keep;
                for (int i = 0; i < excess; i++) {
                    Files.deleteIfExists(all.get(i));
                }
            }
            return Result.success(backups.resolve(name).toString());
        }).whenComplete((r, t) -> plugin.scheduler().sync(() -> {
            if (t != null || r == null || !r.ok) {
                plugin.getLogger().severe("[backup] failed: " + (t != null ? t : r.code));
                return;
            }
            plugin.getLogger().info("[backup] done: " + r.value);
        }));
    }
}
