package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.application.PlayerHub;
import dev.mcagora.economy.Wallet;
import dev.mcagora.util.Money;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Set;

/** 只查询自己的钱包；不再发放或回收实体货币。 */
public final class BalanceCommand implements TabExecutor {
    private final McAgoraPlugin plugin;

    public BalanceCommand(McAgoraPlugin plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        var owner = player.getUniqueId();
        var hub = plugin.playerHub();
        var wallet = plugin.ledger().wallet();
        if (args.length == 0) {
            hub.summary(owner, owner, true, Set.of(PlayerHub.Action.WALLET)).thenAccept(r -> plugin.scheduler().run(player, () -> {
                if (!player.isOnline()) return;
                if (!r.ok) plugin.messages().sendFail(player, r);
                else plugin.messages().send(player, "wallet.show", Money.format(r.value.availableCents()),
                        Money.format(r.value.frozenCents()));
            }));
        } else if (args.length == 1 && args[0].equalsIgnoreCase("history")) {
            wallet.history(owner, 10).thenAccept(r -> plugin.scheduler().run(player, () -> {
                if (!player.isOnline()) return;
                if (!r.ok) plugin.messages().sendFail(player, r);
                else if (r.value.isEmpty()) plugin.messages().send(player, "wallet.empty");
                else {
                    for (Wallet.Entry e : r.value) {
                        if (e.opId().startsWith("audit:")) {
                            plugin.messages().send(player, "wallet.audit-entry", hub.formatTime(e.time()),
                                    labelFor(e.source()), Money.format(e.deltaCents()), e.opId());
                        } else {
                            plugin.messages().send(player, "wallet.entry", hub.formatTime(e.time()),
                                    labelFor(e.source()), Money.format(e.deltaCents()), Money.format(e.feeCents()), e.opId());
                        }
                    }
                }
            }));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("receipt")) {
            wallet.receipt(owner, args[1]).thenAccept(r -> plugin.scheduler().run(player, () -> {
                if (!player.isOnline()) return;
                if (!r.ok) {
                    plugin.messages().sendFail(player, r);
                    return;
                }
                Wallet.Receipt entry = r.value;
                plugin.messages().send(player, "wallet.receipt", entry.opId(), hub.formatTime(entry.createdAt()),
                        labelFor(entry.kind() == Wallet.Kind.FREEZE ? "FREEZE" : entry.source()),
                        Money.format(entry.amountCents()), Money.format(entry.feeCents()),
                        Money.format(entry.after().availableCents()), Money.format(entry.after().frozenCents()));
            }));
        } else {
            plugin.messages().send(player, "wallet.usage");
        }
        return true;
    }

    private String labelFor(String source) {
        return switch (source) {
            case "COMBAT" -> "击杀奖励";
            case "SHOP_BUY" -> "商店购买";
            case "SHOP_SELL" -> "商店出售";
            case "MARKET_BUY" -> "市场购买";
            case "MARKET_SOLD" -> "市场出售";
            case "SPECIAL_BUY" -> "特殊物品购买";
            case "FREEZE" -> "冻结";
            case "RELEASE" -> "解冻";
            case "REFUND", "GUILD_DISSOLVE_REFUND" -> "退款";
            case "CHECKIN" -> "签到";
            case "FUND_DONATE" -> "公会捐献";
            case "TASK_REWARD", "TASK_BONUS" -> "任务奖励";
            case "ONLINE_REWARD" -> "在线奖励";
            default -> "钱包变动";
        };
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        return args.length == 1 ? List.of("history", "receipt").stream()
                .filter(s -> s.startsWith(args[0])).toList() : List.of();
    }
}
