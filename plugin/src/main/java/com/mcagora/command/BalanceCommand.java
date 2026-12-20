package com.mcagora.command;

import com.mcagora.core.ConfigManager;
import com.mcagora.economy.BalanceService;
import com.mcagora.economy.CoinItem;
import com.mcagora.economy.Money;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * /balance 命令（§4.4）：
 *
 * <pre>
 * /balance                     查自己的余额 + 背包金币数
 * /balance &lt;玩家&gt;              管理员查他人
 * /balance deposit all|数量     金币物品 → 余额（1:1，可配置）
 * /balance withdraw 数量        余额 → 金币物品（正整数枚）
 * </pre>
 */
public final class BalanceCommand implements CommandExecutor {

    private final JavaPlugin plugin;
    private final BalanceService balance;
    private final CoinItem coinItem;
    private final ConfigManager config;

    public BalanceCommand(JavaPlugin plugin, BalanceService balance, CoinItem coinItem, ConfigManager config) {
        this.plugin = plugin;
        this.balance = balance;
        this.coinItem = coinItem;
        this.config = config;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            // 控制台允许查询指定玩家
            if (args.length == 1 && sender.hasPermission("guilds.admin")) {
                OfflinePlayer target = plugin.getServer().getOfflinePlayer(args[0]);
                long cents = balance.balance(target.getUniqueId());
                sender.sendMessage("[MCAgora] " + args[0] + " 余额：" + Money.format(cents));
                return true;
            }
            sender.sendMessage("[MCAgora] 控制台仅支持 /balance <玩家名>（管理员）");
            return true;
        }

        if (args.length == 0) {
            long cents = balance.balance(player.getUniqueId());
            int coins = coinItem.count(player.getInventory());
            player.sendMessage("§6[MCAgora]§f 余额：§e" + Money.format(cents)
                    + " 金币§f｜背包" + config.coinDisplayName() + "：§e" + coins
                    + " 枚§f（兑换比 1 枚 = " + Money.format(Money.coinsToCents(1, config.coinExchangeRate())) + "）");
            return true;
        }

        String sub = args[0].toLowerCase();
        switch (sub) {
            case "deposit" -> {
                if (args.length != 2) {
                    player.sendMessage("§6用法：§f/balance deposit <all|数量>");
                    return true;
                }
                int coins;
                if ("all".equalsIgnoreCase(args[1])) {
                    coins = 0;
                } else {
                    try {
                        coins = Integer.parseInt(args[1]);
                    } catch (NumberFormatException e) {
                        player.sendMessage("§c数量必须为正整数或 all");
                        return true;
                    }
                    if (coins <= 0) {
                        player.sendMessage("§c数量必须为正整数或 all");
                        return true;
                    }
                }
                var result = balance.deposit(player, coins);
                player.sendMessage(result.success() ? "§a" + result.message() : "§c" + result.message());
            }
            case "withdraw" -> {
                if (args.length != 2) {
                    player.sendMessage("§6用法：§f/balance withdraw <数量(正整数)>");
                    return true;
                }
                long coins;
                try {
                    coins = Long.parseLong(args[1]);
                } catch (NumberFormatException e) {
                    player.sendMessage("§c数量必须为正整数（枚）");
                    return true;
                }
                var result = balance.withdraw(player, coins);
                player.sendMessage(result.success() ? "§a" + result.message() : "§c" + result.message());
            }
            default -> {
                // /balance <玩家名>（管理员查他人）
                if (sender.hasPermission("guilds.admin")) {
                    OfflinePlayer target = plugin.getServer().getOfflinePlayer(args[0]);
                    long cents = balance.balance(target.getUniqueId());
                    player.sendMessage("§6[MCAgora]§f " + args[0] + " 余额：§e" + Money.format(cents) + " 金币");
                } else {
                    player.sendMessage("§6用法：§f/balance ｜ /balance deposit <all|数量> ｜ /balance withdraw <数量>");
                }
            }
        }
        return true;
    }
}
