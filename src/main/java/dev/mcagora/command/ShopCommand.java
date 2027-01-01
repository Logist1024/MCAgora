package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.shop.ShopCatalog;
import dev.mcagora.shop.ShopSellOps;
import dev.mcagora.shop.TradeActions;
import dev.mcagora.shop.TradeService.Kind;
import dev.mcagora.util.Money;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** 商店命令与菜单只收集意图和展示结果，不直接改账或操作库存。 */
public final class ShopCommand implements TabExecutor {

    private static final Set<String> SUBS = Set.of("buy", "sell", "receipt");

    private final McAgoraPlugin plugin;
    private final Supplier<ShopCatalog> catalog;

    public ShopCommand(McAgoraPlugin plugin, Supplier<ShopCatalog> catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        switch (sub) {
            case "" -> plugin.shopGui().open(player, null, 0);
            case "receipt" -> {
                try {
                    if (args.length != 2) throw new IllegalArgumentException();
                    UUID id = UUID.fromString(args[1]);
                    plugin.trades().service().receipt(player.getUniqueId(), id).thenAccept(result ->
                            plugin.scheduler().sync(() -> {
                                if (!result.ok) plugin.messages().sendFail(player, result);
                                else {
                                    var r = TradeActions.outcome(result);
                                    if (!r.ok) plugin.messages().sendFail(player, r);
                                    else {
                                        String ref = switch (r.value.kind()) {
                                            case BUY -> "投递 pending:" + r.value.reference();
                                            case SELL -> "已入钱包";
                                            case LIST -> "挂单 #" + r.value.reference();
                                        };
                                        plugin.messages().send(player, "shop.receipt", id, r.value.quantity(),
                                                Money.format(r.value.totalCents()), ref);
                                    }
                                }
                            }));
                } catch (IllegalArgumentException ex) {
                    plugin.messages().send(player, "shop.usage");
                }
            }
            case "buy" -> {
                if (args.length < 2 || args.length > 3) {
                    plugin.messages().send(player, "shop.usage");
                    return true;
                }
                int qty = args.length >= 3 ? parseQty(player, args[2]) : 1;
                if (qty <= 0) return true;
                buyDirect(player, args[1], qty);
            }
            case "sell" -> {
                if (args.length < 2 || args.length > 3) {
                    plugin.messages().send(player, "shop.usage");
                    return true;
                }
                int qty = args.length >= 3 ? parseQty(player, args[2]) : 1;
                if (qty <= 0) return true;
                doSell(player, args[1], qty);
            }
            default -> plugin.messages().send(player, "shop.usage");
        }
        return true;
    }

    private int parseQty(Player player, String s) {
        try {
            int n = Integer.parseInt(s);
            if (n <= 0 || n > 512) {
                plugin.messages().send(player, "shop.invalid-qty");
                return -1;
            }
            return n;
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "shop.invalid-qty");
            return -1;
        }
    }

    public void buyDirect(Player player, String key, int qty) {
        buyDirect(player, key, qty, null);
    }

    public void buyDirect(Player player, String key, int qty, Long price) {
        UUID id = UUID.randomUUID();
        plugin.messages().send(player, "asset.processing", id);
        plugin.trades().buy(player.getUniqueId(), id, key, qty, price).whenComplete((r, t) ->
                plugin.scheduler().sync(() -> {
                    if (!player.isOnline()) return;
                    if (t != null) plugin.messages().send(player, "asset.review", id);
                    else if (!r.ok) plugin.messages().sendFail(player, r);
                    else {
                        plugin.messages().send(player, "shop.buy-ok", qty, r.value.name(), Money.format(r.value.cost()));
                        plugin.messages().send(player, "asset.receipt", id + " / pending:" + r.value.pendingId());
                    }
                }));
    }

    public void doSell(Player player, String key, int qty) {
        var inv = player.getInventory();
        int slot = inv.getHeldItemSlot();
        var hand = inv.getItemInMainHand();
        var item = ShopSellOps.snapshot(plugin, slot, hand);
        if (item == null || (!key.equalsIgnoreCase("hand") && Material.matchMaterial(key) != hand.getType())) {
            plugin.messages().send(player, "asset.changed");
            return;
        }
        var entry = catalog.get().entry(hand.getType());
        var name = dev.mcagora.market.ItemCodec.ItemName.of(hand);
        if (entry == null || !entry.sellable()) {
            plugin.messages().send(player, "shop.not-sellable", name);
            return;
        }
        long price = entry.sellCents(plugin.config().market().shopSellRate());
        UUID id = UUID.randomUUID();
        plugin.messages().send(player, "asset.processing", id);
        plugin.trades().submit(player.getUniqueId(), id, Kind.SELL, slot, ShopSellOps.version(item), true, qty, price)
                .thenApply(TradeActions::outcome).whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (!player.isOnline()) return;
                    if (t != null) plugin.messages().send(player, "asset.review", id);
                    else if (!r.ok) plugin.messages().sendFail(player, r);
                    else {
                        plugin.messages().send(player, "shop.sell-ok", qty, name,
                                Money.format(r.value.totalCents()), Money.format(r.value.balance()));
                        plugin.messages().send(player, "asset.receipt", id);
                    }
                }));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return SUBS.stream().filter(s -> s.startsWith(args[0].toLowerCase())).sorted().toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("buy")) {
            List<String> out = new ArrayList<>();
            for (ShopCatalog.Entry e : catalog.get().all()) {
                String n = e.material().name().toLowerCase();
                if (n.startsWith(args[1].toLowerCase())) out.add(n);
            }
            return out;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("sell")) {
            List<String> out = new ArrayList<>(List.of("hand"));
            for (ShopCatalog.Entry e : catalog.get().all()) {
                if (!e.sellable()) continue;
                String n = e.material().name().toLowerCase();
                if (n.startsWith(args[1].toLowerCase())) out.add(n);
            }
            return out;
        }
        return List.of();
    }
}
