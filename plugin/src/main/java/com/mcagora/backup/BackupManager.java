package com.mcagora.backup;

import com.mcagora.audit.AuditLogger;
import com.mcagora.storage.Database;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Comparator;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * 备份管理（§11.8）：备份前对 SQLite 做 checkpoint（WAL 合并）→ 拷贝 .db 至备份目录 →
 * 保留最近 N 份（默认 7）。整个流程在串行写队列上独占执行（排队到它时所有写事务均已提交）。
 *
 * <p>恢复演练（DoD）：停服 → 用备份文件替换 data/mcagora.db → 启服 → 核对数据。
 * 不提供游戏内恢复命令（防误操作，恢复必须停服进行）。</p>
 */
public final class BackupManager {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final JavaPlugin plugin;
    private final Database db;
    private final int keep;

    public BackupManager(JavaPlugin plugin, Database db, int keep) {
        this.plugin = plugin;
        this.db = db;
        this.keep = keep;
    }

    /** 备份目录。 */
    public File backupDir() {
        return new File(plugin.getDataFolder(), "backups");
    }

    /** 异步备份（完成后回调 true/false）。 */
    public void runAsync(Consumer<Boolean> done) {
        db.submitRaw("backup", conn -> {
            boolean ok = runInternal(conn);
            if (ok) {
                AuditLogger.log(conn, "SERVER", AuditLogger.ADMIN_BACKUP, null, null, "scheduled/manual backup");
            }
            return ok;
        }).whenComplete((ok, err) -> {
            if (done != null) {
                done.accept(err == null && Boolean.TRUE.equals(ok));
            }
            if (err != null) {
                plugin.getLogger().log(Level.SEVERE, "备份任务失败", err);
            }
        });
    }

    /** 同步备份（测试/演练用）。 */
    public boolean run() {
        try {
            Boolean ok = db.writeQueue().submitRaw("backup", conn -> {
                boolean r = runInternal(conn);
                if (r) {
                    AuditLogger.log(conn, "SERVER", AuditLogger.ADMIN_BACKUP, null, null, "manual backup");
                }
                return r;
            }).get(120, java.util.concurrent.TimeUnit.SECONDS);
            return Boolean.TRUE.equals(ok);
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "备份失败", e);
            return false;
        }
    }

    private boolean runInternal(java.sql.Connection conn) {
        try {
            // 1. checkpoint（合并 WAL；raw 模式下 conn 即写连接，autocommit，PRAGMA 可执行）
            try (var st = conn.createStatement(); var rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                // busy 标志非 0 时仍继续拷贝当前快照（保底一致性）
                if (rs.next() && rs.getInt(1) != 0) {
                    plugin.getLogger().warning("checkpoint busy=" + rs.getInt(1) + "（继续拷贝当前快照）");
                }
            }
            // 2. 拷贝
            if (!backupDir().exists() && !backupDir().mkdirs()) {
                plugin.getLogger().severe("无法创建备份目录: " + backupDir());
                return false;
            }
            String stamp = LocalDateTime.now(ZoneId.systemDefault()).format(STAMP);
            File target = new File(backupDir(), "mcagora-" + stamp + ".db");
            Files.copy(db.file().toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            plugin.getLogger().info("备份完成: " + target.getName() + " (" + target.length() + " bytes)");
            // 3. 保留最近 N 份
            prune();
            return true;
        } catch (IOException | java.sql.SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "备份执行失败", e);
            return false;
        }
    }

    private void prune() {
        File[] files = backupDir().listFiles((d, n) -> n.startsWith("mcagora-") && n.endsWith(".db"));
        if (files == null || files.length <= keep) {
            return;
        }
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = keep; i < files.length; i++) {
            if (files[i].delete()) {
                plugin.getLogger().info("清理过期备份: " + files[i].getName());
            }
        }
    }
}
