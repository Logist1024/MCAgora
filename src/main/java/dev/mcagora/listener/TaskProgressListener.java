package dev.mcagora.listener;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每日任务进度监听（§4.5）：采集（破坏方块）与击杀（玩家或其驯服生物击杀敌对生物）。
 * 高频事件只做内存累加（§P1 约束 7），每 30 秒/退服时经串行队列落库；
 * 崩溃最多丢 30 秒进度。创造模式不计进度（§4.5 防刷）。
 * 交易进度由 MarketService 成交事务回调驱动（不在本监听）。
 * 任务刚完成时给在线玩家发聊天提示（D-034；落库才有结果，最多延迟 30 秒）。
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
        // 击杀任务只数怪物（§4.5）：动物、村民、盔甲架不计（D-031）
        if (!dev.mcagora.util.Mobs.isMonster(e.getEntity().getClass())) return;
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

    /** 周期落库（主线程调度）：把内存缓冲经串行队列写入任务进度；有任务刚完成时发聊天提示。 */
    public void flush() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, long[]> en : buffer.entrySet()) {
            UUID uuid = en.getKey();
            long[] counts = en.getValue();
            if (counts[0] > 0) {
                int delta = (int) Math.min(counts[0], Integer.MAX_VALUE);
                counts[0] = 0;
                tellIfDone(uuid, plugin.tasks().flushProgress(uuid, TaskService.TYPE_GATHER, delta, now));
            }
            if (counts[1] > 0) {
                int delta = (int) Math.min(counts[1], Integer.MAX_VALUE);
                counts[1] = 0;
                tellIfDone(uuid, plugin.tasks().flushProgress(uuid, TaskService.TYPE_KILL, delta, now));
            }
        }
    }

    private void tellIfDone(UUID uuid, CompletableFuture<Result<TaskService.FlushOutcome>> flush) {
        flush.whenComplete((r, t) -> plugin.scheduler().sync(() -> {
            if (t == null && r != null && r.ok) tellOutcome(uuid, r.value.done());
        }));
    }

    /** 任务刚完成时给在线玩家发聊天提示（主线程调用；玩家不在线则不补发）。 */
    public void tellOutcome(UUID uuid, TaskService.ProgressOutcome outcome) {
        Player p = Bukkit.getPlayer(uuid);
        if (p == null || outcome == null || outcome.nothing()) return;
        for (TaskService.TaskDone d : outcome.tasks()) {
            plugin.messages().send(p, "tasks.done", TaskService.taskLabel(d.type(), d.target()),
                    Money.format(d.rewardCents()));
        }
        if (outcome.bonusCents() > 0) {
            plugin.messages().send(p, "tasks.all-done", Money.format(outcome.bonusCents()));
        }
    }

    /** 退服：立即落库并清理缓冲（人要走了，不发完成提示）。 */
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
