package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.economy.CoinMath;
import dev.mcagora.util.Money;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /balance [deposit [all|数量] | withdraw <数量>]（§4.4，1:1 可配置）。
 *
 * 主线程边界（防刷钱）：
 * - deposit：主线程先移除背包金币 → 队列事务加余额+审计；失败回主线程原额退还（宁丢勿刷）。
 * - withdraw：主线程预检背包空间 → 队列事务先扣余额+审计 → 回主线程发放；发放不完整则补偿退回差额。
 * - 每玩家同一时刻仅允许一笔在途资金操作（busy 集合），杜绝重复提交。
 */
public final class BalanceCommand implements TabExecutor {

    private final McAgoraPlugin plugin;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();

    public BalanceCommand(McAgoraPlugin plugin) {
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
            case "deposit" -> handleDeposit(player, args.length >= 2 ? args[1] : "all");
            case "withdraw" -> {
                if (args.length < 2) {
                    plugin.messages().send(player, "balance.withdraw-usage");
                } else {
                    handleWithdraw(player, args[1]);
                }
            }
            case "" -> showBalance(player);
            default -> {
                plugin.messages().send(player, "balance.deposit-usage");
                plugin.messages().send(player, "balance.withdraw-usage");
            }
        }
        return true;
    }

    private void showBalance(Player player) {
        var acc = plugin.cache().account(player.getUniqueId());
        long balance = acc == null ? 0L : acc.balanceCents();
        plugin.messages().send(player, "balance.show", "balance", Money.format(balance));
    }

    private void handleDeposit(Player player, String amountArg) {
        UUID uuid = player.getUniqueId();
        if (!busy.add(uuid)) {
            plugin.messages().send(player, "balance.busy");
            return;
        }
        int available = plugin.coinItem().countCoins(player.getInventory());
        if (available <= 0) {
            busy.remove(uuid);
            plugin.messages().send(player, "balance.deposit-no-coins");
            return;
        }
        int coins;
        if (amountArg.equalsIgnoreCase("all")) {
            coins = available;
        } else {
            try {
                int parsed = Integer.parseInt(amountArg);
                if (parsed <= 0) throw new NumberFormatException();
                coins = parsed;
            } catch (NumberFormatException e) {
                busy.remove(uuid);
                plugin.messages().send(player, "balance.deposit-usage");
                return;
            }
            if (coins > available) {
                busy.remove(uuid);
                plugin.messages().send(player, "balance.deposit-not-enough", available);
                return;
            }
        }

        // 1) 主线程先扣物（此步不可逆，失败则全额退还）
        int taken = plugin.coinItem().takeCoins(player.getInventory(), coins);
        long cents = CoinMath.coinsToBalanceCents(taken, plugin.config().coinRate());

        // 2) 队列事务加余额 + 审计；3) 回主线程反馈/退还
        plugin.ledger().deposit(uuid, cents, System.currentTimeMillis(),
                        "inventory", "coins=" + taken, "error.internal")
                .whenComplete((r, t) -> plugin.scheduler().run(player, () -> {
                    busy.remove(uuid);
                    boolean ok = t == null && r != null && r.ok;
                    if (!ok && player.isOnline()) {
                        // 失败：物品原额退回背包
                        int back = plugin.coinItem().giveCoins(player.getInventory(), taken);
                        if (back > 0) {
                            plugin.getLogger().warning("deposit refund overflow " + back + " for " + uuid);
                        }
                        if (r != null && !r.ok) {
                            plugin.messages().send(player, "balance.failed",
                                    plugin.messages().raw(r.code, r.args));
                        } else {
                            plugin.messages().send(player, "balance.failed", "内部错误");
                        }
                    } else if (ok && player.isOnline()) {
                        plugin.messages().send(player, "balance.deposit-success",
                                taken, Money.format(cents), Money.format(r.value));
                    }
                }));
    }

    private void handleWithdraw(Player player, String amountArg) {
        UUID uuid = player.getUniqueId();
        int coins;
        try {
            coins = Integer.parseInt(amountArg);
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "balance.withdraw-invalid");
            return;
        }
        if (coins <= 0) {
            plugin.messages().send(player, "balance.withdraw-invalid");
            return;
        }
        if (!busy.add(uuid)) {
            plugin.messages().send(player, "balance.busy");
            return;
        }
        int capacity = plugin.coinItem().freeCoinCapacity(player.getInventory());
        if (capacity < coins) {
            busy.remove(uuid);
            plugin.messages().send(player, "balance.withdraw-no-space", (coins + 63) / 64);
            return;
        }
        long cost = CoinMath.coinsToBalanceCents(coins, plugin.config().coinRate());

        // 1) 队列事务先扣余额 + 审计；2) 回主线程发放；3) 发放不完整补偿退回余额
        plugin.ledger().withdraw(uuid, cost, System.currentTimeMillis(),
                        "inventory", "coins=" + coins, "balance.withdraw-insufficient")
                .whenComplete((r, t) -> plugin.scheduler().run(player, () -> {
                    busy.remove(uuid);
                    boolean ok = t == null && r != null && r.ok;
                    if (!ok) {
                        if (player.isOnline()) {
                            if (r != null && !r.ok) {
                                plugin.messages().sendFail(player, r);
                            } else {
                                plugin.messages().send(player, "error.internal");
                            }
                        }
                        return;
                    }
                    if (!player.isOnline()) {
                        // 玩家已离线无法发放物品：全额补偿退回余额（净零）
                        plugin.ledger().refund(uuid, cost, System.currentTimeMillis(),
                                "withdraw-offline-compensation coins=" + coins);
                        return;
                    }
                    int leftover = plugin.coinItem().giveCoins(player.getInventory(), coins);
                    int given = coins - leftover;
                    if (leftover > 0) {
                        long refund = CoinMath.coinsToBalanceCents(leftover, plugin.config().coinRate());
                        plugin.messages().send(player, "balance.withdraw-partial",
                                coins, leftover);
                        plugin.ledger().refund(uuid, refund, System.currentTimeMillis(),
                                "withdraw-compensation coins=" + leftover);
                    }
                    if (given > 0) {
                        plugin.messages().send(player, "balance.withdraw-success",
                                given,
                                Money.format(CoinMath.coinsToBalanceCents(given, plugin.config().coinRate())),
                                Money.format(r.value));
                    }
                }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("deposit", "withdraw").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("deposit")) {
            return List.of("all", "1", "10", "64").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase())).toList();
        }
        return List.of();
    }
}
