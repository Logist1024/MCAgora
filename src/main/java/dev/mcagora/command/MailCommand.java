package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.market.DeliveryFlow;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * /mail（§4.6）：打开邮箱 GUI；/mail claim [id|all] 命令式领取。
 * 领取 = 先删邮箱记录（tx）→ 主线程发放 → 溢出回邮箱（满则托管）。
 */
public final class MailCommand implements TabExecutor {

    private final McAgoraPlugin plugin;

    public MailCommand(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        switch (sub) {
            case "" -> plugin.mailGui().open(player);
            case "all", "claim" -> {
                if (sub.equals("claim") && args.length >= 2 && !"all".equalsIgnoreCase(args[1])) {
                    try {
                        doClaim(player, Long.parseLong(args[1]));
                    } catch (NumberFormatException e) {
                        plugin.messages().send(player, "mail.usage");
                    }
                } else {
                    doClaimAll(player);
                }
            }
            default -> plugin.messages().send(player, "mail.usage");
        }
        return true;
    }

    /** 领取单件：先删记录再发放（宁丢勿刷）；失败回邮箱。 */
    public void doClaim(Player player, long mailId) {
        var box = new MarketCommand.UUIDBox(player.getUniqueId());
        plugin.delivery().takeMail(box.uuid, mailId, System.currentTimeMillis())
                .whenComplete((row, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || row == null) {
                        plugin.messages().send(player, "mail.not-found");
                        return;
                    }
                    DeliveryFlow.claim(plugin, player, row);
                }));
    }

    /** 全部领取。 */
    public void doClaimAll(Player player) {
        var box = new MarketCommand.UUIDBox(player.getUniqueId());
        plugin.delivery().takeAllMail(box.uuid, System.currentTimeMillis())
                .whenComplete((rows, t) -> plugin.scheduler().sync(() -> {
                    if (t != null) {
                        plugin.messages().send(player, "error.internal");
                        return;
                    }
                    if (rows.isEmpty()) {
                        plugin.messages().send(player, "mail.empty");
                        return;
                    }
                    int total = 0;
                    for (var row : rows) {
                        DeliveryFlow.claim(plugin, player, row);
                        total++;
                    }
                    plugin.messages().send(player, "mail.claim-all-done", total);
                    // 托管物品随邮箱腾空自动转入
                    plugin.delivery().escrowSweep(System.currentTimeMillis());
                }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("claim").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        }
        return List.of();
    }
}
