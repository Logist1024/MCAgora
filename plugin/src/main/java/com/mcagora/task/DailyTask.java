package com.mcagora.task;

import com.mcagora.backup.BackupManager;
import com.mcagora.core.ConfigManager;
import com.mcagora.guild.TreasuryService;
import com.mcagora.storage.Database;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.logging.Level;

/**
 * 每日任务（服务器时区，§4.5）：
 *
 * <ul>
 *   <li><b>0 点日结</b>：资金池预警全服巡检（公告每日一次，§3.7）；</li>
 *   <li><b>备份时刻</b>（默认凌晨 4 点，§11.8）：checkpoint + 拷贝 + 保留 7 份。</li>
 * </ul>
 *
 * <p>实现：异步每 60 秒 tick，以 meta 表持久化 last_sweep_date / last_backup_date，
 * 重启不重复执行；预警广播回主线程（Bukkit API 线程约束）。</p>
 */
public final class DailyTask {

    private final JavaPlugin plugin;
    private final Database db;
    private final ConfigManager config;
    private final TreasuryService treasury;
    private final BackupManager backup;
    private volatile BukkitTask task;

    public DailyTask(JavaPlugin plugin, Database db, ConfigManager config,
                     TreasuryService treasury, BackupManager backup) {
        this.plugin = plugin;
        this.db = db;
        this.config = config;
        this.treasury = treasury;
        this.backup = backup;
    }

    public void start() {
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::tick, 20L * 15, 20L * 60);
        plugin.getLogger().info("每日任务已启动（每 60s 检查；0 点预警巡检 / "
                + config.backupHour() + " 点备份，时区 " + config.timezone() + "）");
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private void tick() {
        ZoneId zone = config.timezone();
        LocalDate today = LocalDate.now(zone);
        LocalDateTime now = LocalDateTime.now(zone);

        // ---- 0 点日结：预警巡检（回主线程执行广播）----
        if (!today.toString().equals(metaGet("last_sweep_date"))) {
            metaSet("last_sweep_date", today.toString());
            Bukkit.getScheduler().runTask(plugin, () -> {
                try {
                    treasury.dailyWarningSweep();
                    plugin.getLogger().info("[日结] 资金池预警巡检完成（" + today + "）");
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING, "预警巡检失败", e);
                }
            });
        }

        // ---- 备份时刻（backupHour 点后首次 tick 触发，每日一次）----
        if (now.getHour() >= config.backupHour() && !today.toString().equals(metaGet("last_backup_date"))) {
            metaSet("last_backup_date", today.toString());
            backup.runAsync(ok -> {
                if (ok) {
                    plugin.getLogger().info("[备份] 每日备份完成（" + today + "）");
                }
            });
        }
    }

    // ---- meta 表读写 ----
    private String metaGet(String key) {
        try {
            String v = db.read(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT value FROM meta WHERE key=?")) {
                    ps.setString(1, key);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getString(1) : null;
                    }
                }
            });
            return v;
        } catch (SQLException e) {
            return null;
        }
    }

    private void metaSet(String key, String value) {
        try {
            db.submitSync("meta-set", conn -> {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO meta(key, value) VALUES (?,?)
                        ON CONFLICT(key) DO UPDATE SET value=excluded.value
                        """)) {
                    ps.setString(1, key);
                    ps.setString(2, value);
                    ps.executeUpdate();
                }
                return null;
            });
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "meta 写入失败: " + key, e);
        }
    }
}
