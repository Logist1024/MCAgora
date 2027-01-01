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

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 每日任务进度监听（§4.5）：采集（破坏方块）与击杀（玩家或其驯服生物击杀敌对生物）。
 * 高频事件只做内存累加（§P1 约束 7），每 30 秒/退服时经串行队列落库；
 * 未落库的缓冲在进程崩溃时可能丢失。创造模式不计进度（§4.5 防刷）。
 * 交易进度由 MarketService 成交事务回调驱动（不在本监听）。
 * 任务刚完成时给在线玩家发聊天提示（D-034；落库才有结果，最多延迟 30 秒）。
 */
public final class TaskProgressListener implements Listener {

    private final McAgoraPlugin plugin;
    private final ProgressBuffer buffer = new ProgressBuffer();

    public TaskProgressListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        if (p.getGameMode() == GameMode.CREATIVE) return;
        buffer.record(p.getUniqueId(), TaskService.TYPE_GATHER, System.currentTimeMillis(), plugin.config().timezone());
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
        buffer.record(killer.getUniqueId(), TaskService.TYPE_KILL, System.currentTimeMillis(), plugin.config().timezone());
    }

    /** 周期落库（主线程调度）：把内存缓冲经串行队列写入任务进度；有任务刚完成时发聊天提示。 */
    public void flush() {
        flush(null);
    }

    private void flush(UUID owner) {
        for (var batch : buffer.take(owner)) {
            UUID uuid = batch.key().owner();
            if (TaskService.TYPE_GATHER.equals(batch.key().type())) {
                tellIfDone(uuid, plugin.tasks().flushProgress(uuid, TaskService.TYPE_GATHER,
                        batch.delta(), batch.at()), batch, owner == null);
            } else {
                tellIfDone(uuid, plugin.tasks().flushProgress(uuid, TaskService.TYPE_KILL,
                        batch.delta(), batch.at()), batch, owner == null);
            }
        }
    }

    private void tellIfDone(UUID uuid, CompletableFuture<Result<TaskService.FlushOutcome>> flush,
                            ProgressBuffer.Batch batch, boolean notify) {
        flush.whenComplete((r, t) -> {
            if (t != null || r == null || "error.uncertain".equals(r.code)) {
                plugin.getLogger().severe("[tasks] 进度提交结果不明，请核查：" + batch.key().day() + " " + batch.key().type());
            } else if (!r.ok) {
                buffer.restore(batch);
                plugin.getLogger().warning("[tasks] 进度未写入，已退回内存缓冲，若停服将丢失：" + r.code);
            } else if (notify) {
                plugin.scheduler().sync(() -> tellOutcome(uuid, r.value.done()));
            }
        });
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
        flush(uuid);
    }
}
