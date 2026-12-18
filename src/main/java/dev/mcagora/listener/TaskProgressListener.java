package dev.mcagora.listener;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.task.TaskService;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.GameMode;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每日任务进度监听（§4.5）：采集（破坏方块）与击杀（玩家或其驯服生物击杀）。
 * 高频事件只做内存累加（§P1 约束 7），每 30 秒/退服时经串行队列落库；
 * 崩溃最多丢 30 秒进度。创造模式不计进度（§4.5 防刷）。
 * 交易进度由 MarketService 成交事务回调驱动（不在本监听）。
 */
public final class TaskProgressListener implements Listener {

    private final McAgoraPlugin plugin;
    /** uuid → [gather, kill] 内存缓冲（仅主线程读写）。 */
    private final Map<UUID, long[]> buffer = new ConcurrentHashMap<>();

    public TaskProgressListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (p.getGameMode() == GameMode.CREATIVE) return;
        buffer.computeIfAbsent(p.getUniqueId(), k -> new long[2])[0]++;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKill(EntityDeathEvent e) {
        if (!(e.getEntity().getLastDamageCause()
                instanceof org.bukkit.event.entity.EntityDamageByEntityEvent ev)) return;
        Player killer = null;
        if (ev.getDamager() instanceof Player p) {
            killer = p;
        } else if (ev.getDamager() instanceof Tameable pet && pet.isTamed()
                && pet.getOwner() instanceof Player owner) {
            killer = owner;
        } else if (ev.getDamager() instanceof org.bukkit.entity.Projectile proj
                && proj.getShooter() instanceof Player shooter) {
            killer = shooter;
        }
        if (killer == null || killer.getGameMode() == GameMode.CREATIVE) return;
        buffer.computeIfAbsent(killer.getUniqueId(), k -> new long[2])[1]++;
    }

    /** 周期落库（主线程调度）：把内存缓冲经串行队列写入任务进度。 */
    public void flush() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, long[]> en : buffer.entrySet()) {
            long[] counts = en.getValue();
            if (counts[0] > 0) {
                plugin.tasks().flushProgress(en.getKey(), TaskService.TYPE_GATHER,
                        (int) Math.min(counts[0], Integer.MAX_VALUE), now);
                counts[0] = 0;
            }
            if (counts[1] > 0) {
                plugin.tasks().flushProgress(en.getKey(), TaskService.TYPE_KILL,
                        (int) Math.min(counts[1], Integer.MAX_VALUE), now);
                counts[1] = 0;
            }
        }
    }

    /** 退服：立即落库并清理缓冲。 */
    public void flushAndDrop(UUID uuid) {
        long[] counts = buffer.remove(uuid);
        if (counts == null) return;
        long now = System.currentTimeMillis();
        if (counts[0] > 0) {
            plugin.tasks().flushProgress(uuid, TaskService.TYPE_GATHER, (int) counts[0], now);
        }
        if (counts[1] > 0) {
            plugin.tasks().flushProgress(uuid, TaskService.TYPE_KILL, (int) counts[1], now);
        }
    }
}
