package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.market.DeliveryFlow;
import dev.mcagora.market.DeliveryService.Receipt;
import dev.mcagora.util.Result;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 邮箱、领取与本人投递凭证。全领必须显式指定，不能把缺失编号解释为全领。 */
public final class MailCommand implements TabExecutor {
    private final McAgoraPlugin plugin;

    public MailCommand(McAgoraPlugin plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        if (args.length == 0) {
            plugin.mailGui().open(player);
        } else if (args.length == 1 && args[0].equalsIgnoreCase("all")) {
            doClaimAll(player);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("claim")) {
            try {
                if (args[1].equalsIgnoreCase("all")) doClaimAll(player);
                else doClaim(player, Long.parseLong(args[1]));
            } catch (NumberFormatException e) {
                plugin.messages().send(player, "mail.usage");
            }
        } else if (args.length <= 2 && args[0].equalsIgnoreCase("receipt")) {
            show(player, plugin.delivery().receipts(player.getUniqueId(), args.length == 1 ? null : args[1]));
        } else {
            plugin.messages().send(player, "mail.usage");
        }
        return true;
    }

    public void doClaim(Player player, long mailId) { claim(player, mailId); }
    public void doClaimAll(Player player) { claim(player, null); }

    private void claim(Player player, Long mailId) {
        UUID request = UUID.randomUUID();
        plugin.messages().send(player, "mail.processing", request);
        show(player, DeliveryFlow.claim(plugin, player.getUniqueId(), mailId, request, System.currentTimeMillis()));
    }

    private void show(Player player, CompletableFuture<Result<List<Receipt>>> future) {
        future.whenComplete((result, error) -> plugin.scheduler().sync(() -> {
            if (!player.isOnline()) return;
            if (error != null) plugin.messages().send(player, "error.internal");
            else if (!result.ok) plugin.messages().sendFail(player, result);
            else if (result.value.isEmpty()) plugin.messages().send(player, "mail.not-found");
            else for (var row : result.value) {
                String state = switch (row.state()) {
                    case "QUEUED" -> "等待投递";
                    case "APPLYING" -> "投递中";
                    case "MAILED" -> "余量已转回邮箱";
                    case "ESCROW" -> "余量已转入托管";
                    case "DONE" -> "投递完成";
                    default -> "待核对，数量以核对结果为准";
                };
                plugin.messages().send(player, "mail.receipt", row.operationId() + "（来源 #" + row.sourceId() + "）",
                        row.given(), row.remaining(), state);
                if (row.state().equals("REVIEW")) plugin.messages().send(player, "mail.review", row.operationId());
            }
        }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) return List.of("claim", "receipt").stream()
                .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        if (args.length == 2 && args[0].equalsIgnoreCase("claim")) return List.of("all");
        return List.of();
    }
}
