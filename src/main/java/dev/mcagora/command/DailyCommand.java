package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.util.Money;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * /checkin 每日签到（§8.6）与 /tasks 任务/日常 GUI 入口。
 */
public final class DailyCommand implements TabExecutor {

    private final McAgoraPlugin plugin;

    public DailyCommand(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        if (cmd.getName().equalsIgnoreCase("tasks")) {
            plugin.tasksGui().open(player);
            return true;
        }
        doCheckin(player);
        return true;
    }

    /** 签到执行。 */
    public void doCheckin(Player player) {
        var box = new MarketCommand.UUIDBox(player.getUniqueId());
        long now = System.currentTimeMillis();
        plugin.daily().checkin(box.uuid, now)
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(player, r);
                        else plugin.messages().send(player, "error.internal");
                        if (t != null) plugin.getLogger().warning("[checkin] " + t);
                        return;
                    }
                    // 连签天数与连签奖励读配置，不再写死在文案里（D-035）
                    var rules = plugin.config().market();
                    plugin.messages().send(player, "daily.checkin-ok",
                            Money.format(r.value.rewardCents()), r.value.streak(),
                            rules.checkinStreakDays(), Money.format(rules.checkinStreakCents()));
                }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        return List.of();
    }
}
