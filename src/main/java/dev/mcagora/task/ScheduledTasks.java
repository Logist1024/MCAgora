package dev.mcagora.task;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 周期任务（主线程调度）：
 * - 每 60s：资金池预警评估、会长失联移交检查、每日备份触发；
 * - 每 5min：在线玩家 last_seen 批量刷新（会长离线判定依据，§3.5）。
 */
public final class ScheduledTasks {

    private final McAgoraPlugin plugin;
    private BukkitTask minuteTask;
    private BukkitTask seenTask;
    private BukkitTask halfMinuteTask;
    private volatile String lastBackupDay = "";

    public ScheduledTasks(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        minuteTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickMinute, 20L * 30, 20L * 60);
        seenTask = Bukkit.getScheduler().runTaskTimer(plugin, this::touchSeen, 20L * 120, 20L * 300);
        halfMinuteTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickHalfMinute,
                20L * 30, 20L * 30);
    }

    public void stop() {
        if (minuteTask != null) minuteTask.cancel();
        if (seenTask != null) seenTask.cancel();
        if (halfMinuteTask != null) halfMinuteTask.cancel();
    }

    private void tickMinute() {
        long now = System.currentTimeMillis();
        plugin.fundWarn().evaluate(now);
        plugin.fundWarn().autoTransferCheck(now);
        landSettle(now);
        marketSweep(now);
        onlineTick(now);
        maybeBackup(now);
    }

    /** 任务进度缓冲落库 + 投递泵送（每 30 秒）。 */
    private void tickHalfMinute() {
        plugin.taskProgress().flush();
        dev.mcagora.market.DeliveryFlow.pump(plugin);
    }

    /** 市场清扫（§8.5/§4.6）：过期下架退还、托管回填邮箱、投递兜底。 */
    private void marketSweep(long now) {
        plugin.market().sweepExpired(now).whenComplete((n, t) -> plugin.scheduler().sync(() -> {
            if (t != null) {
                plugin.getLogger().warning("[market-sweep] " + t);
                return;
            }
            if (n > 0) {
                plugin.getLogger().info("[market] 过期下架 " + n + " 单");
                dev.mcagora.market.DeliveryFlow.pump(plugin);
            }
        }));
        plugin.delivery().escrowSweep(now);
        dev.mcagora.market.DeliveryFlow.pump(plugin);
    }

    /** 在线时长落库 + 在线奖励（§8.6，每分钟 60 秒粒度）。 */
    private void onlineTick(long now) {
        List<UUID> online = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            online.add(p.getUniqueId());
        }
        if (online.isEmpty()) return;
        plugin.daily().onlineTick(online, 60, now);
    }

    /**
     * 领地日结（§5.5）：每分钟尝试一次；是否真的有"当天未结算"由持久化 last_settled_day 决定
     * （幂等，不依赖定时器准点）；结果回主线程派发通知与清容器（决策 D-006/D-010）。
     */
    private void landSettle(long now) {
        plugin.land().settleAll(now).whenComplete((report, t) -> plugin.scheduler().sync(() -> {
            if (t != null) {
                plugin.getLogger().warning("[land-settle] " + t);
                return;
            }
            dev.mcagora.land.LandNotifier.dispatch(plugin, report.notices());
            for (int plot : report.plotsToClear()) {
                dev.mcagora.land.LandReleaseFlow.clearAndComplete(plugin, plot);
            }
        }));
    }

    private void touchSeen() {
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            plugin.ledger().touch(p.getUniqueId(), p.getName(), now);
        }
    }

    private void maybeBackup(long now) {
        if (!plugin.config().backupEnabled()) return;
        String today = LocalDate.now(plugin.config().timezone()).toString();
        if (today.equals(lastBackupDay)) return;
        LocalDateTime ldt = LocalDateTime.now(plugin.config().timezone());
        boolean reached = ldt.toLocalTime().isAfter(plugin.config().backupTime())
                || ldt.toLocalTime().equals(plugin.config().backupTime());
        if (!reached) return;
        lastBackupDay = today;
        plugin.backup().runNow();
    }
}
