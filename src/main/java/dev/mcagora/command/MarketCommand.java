package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.shop.ShopSellOps;
import dev.mcagora.shop.TradeActions;
import dev.mcagora.shop.TradeService.Kind;
import dev.mcagora.market.DeliveryFlow;
import dev.mcagora.market.ItemCodec;
import dev.mcagora.market.MarketService;
import dev.mcagora.util.Money;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Set;

/**
 * /market（§4.3）：browse 浏览（GUI）、sell 手持上架、buy <id>、cancel <id>、mine 我的挂单。
 * 上架：记录选中槽物品 → 申请凭证 → 主线程复核并扣物 → 单次结算；
 * 购买：成交同事务 → 泵送投递。
 */
public final class MarketCommand implements TabExecutor {

    private static final Set<String> SUBS = Set.of("browse", "sell", "buy", "cancel", "mine");

    private final McAgoraPlugin plugin;

    public MarketCommand(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        String sub = args.length == 0 ? "browse" : args[0].toLowerCase();
        switch (sub) {
            case "browse", "" -> plugin.marketGui().openBrowse(player, 0);
            case "mine" -> plugin.marketGui().openMine(player, 0);
            case "sell" -> {
                if (args.length >= 2) {
                    if (args.length > 3) {
                        plugin.messages().send(player, "market.usage");
                        return true;
                    }
                    int qty = player.getInventory().getItemInMainHand().getAmount();
                    if (args.length >= 3) {
                        qty = parseQty(player, args[2]);
                        if (qty < 0) return true;
                    }
                    doListHand(player, args[1], qty, null);
                } else {
                    beginListPrompt(player);
                }
            }
            case "buy" -> {
                if (args.length < 2) {
                    plugin.messages().send(player, "market.usage");
                    return true;
                }
                try {
                    doBuy(player, Long.parseLong(args[1]));
                } catch (NumberFormatException e) {
                    plugin.messages().send(player, "market.usage");
                }
            }
            case "cancel" -> {
                if (args.length < 2) {
                    plugin.messages().send(player, "market.usage");
                    return true;
                }
                try {
                    doCancel(player, Long.parseLong(args[1]));
                } catch (NumberFormatException e) {
                    plugin.messages().send(player, "market.usage");
                }
            }
            default -> plugin.messages().send(player, "market.usage");
        }
        return true;
    }

    private int parseQty(Player player, String s) {
        try {
            int n = Integer.parseInt(s);
            if (n <= 0) {
                plugin.messages().send(player, "market.invalid-qty");
                return -1;
            }
            return n;
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "market.invalid-qty");
            return -1;
        }
    }

    // ---------- 上架 ----------

    /** GUI 入口：聊天栏输入单价（Prompts），整组手持物品上架。 */
    public void beginListPrompt(Player player) {
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand.getType().isAir()) {
            plugin.messages().send(player, "market.hand-empty");
            return;
        }
        int slot = player.getInventory().getHeldItemSlot();
        String version = ShopSellOps.version(ShopSellOps.snapshot(plugin, slot, hand));
        plugin.prompts().begin(player.getUniqueId(), new Prompts.Prompt(
                Prompts.Type.MARKET_LIST, -1, null, System.currentTimeMillis() + 30_000, version));
        player.closeInventory();
        plugin.messages().send(player, "market.list-prompt",
                ItemCodec.ItemName.of(hand), hand.getAmount());
    }

    /** 上架执行（命令直接带价，或 Prompts 输入价格回调）。 */
    public void doListHand(Player player, String priceInput, int qty, String expectedVersion) {
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand.getType().isAir()) {
            plugin.messages().send(player, "market.hand-empty");
            return;
        }
        long unitPrice;
        try {
            unitPrice = Money.parseCents(priceInput.trim());
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "market.invalid-price");
            return;
        }
        if (unitPrice <= 0) {
            plugin.messages().send(player, "market.invalid-price");
            return;
        }
        int slot = player.getInventory().getHeldItemSlot();
        String version = expectedVersion == null ? ShopSellOps.version(ShopSellOps.snapshot(plugin, slot, hand))
                : expectedVersion;
        var name = ItemCodec.ItemName.of(hand);
        var id = java.util.UUID.randomUUID();
        plugin.messages().send(player, "asset.processing", id);
        plugin.trades().submit(player.getUniqueId(), id, Kind.LIST, slot, version, true, qty, unitPrice)
                .thenApply(TradeActions::outcome).whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (!player.isOnline()) return;
                    if (t != null) plugin.messages().send(player, "asset.review", id);
                    else if (!r.ok) plugin.messages().sendFail(player, r);
                    else {
                        plugin.messages().send(player, "market.list-ok", name, qty,
                                Money.format(unitPrice), Money.format(r.value.totalCents()));
                        plugin.messages().send(player, "asset.receipt", id);
                    }
                }));
    }

    // ---------- 购买 / 取消 ----------

    public void doBuy(Player player, long listingId) {
        UUIDBox u = new UUIDBox(player.getUniqueId());
        plugin.trades().buyListing(u.uuid, listingId)
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(player, r);
                        else plugin.messages().send(player, "error.internal");
                        if (t != null) plugin.getLogger().warning("[market-buy] " + t);
                        return;
                    }
                    MarketService.BuyResult b = r.value;
                    plugin.messages().send(player, "market.buy-ok",
                            b.sellerName(), Money.format(b.paidCents()));
                    plugin.messages().send(player, "asset.receipt", "market:" + listingId + " / pending:" + b.pendingId());
                    // 交易类任务刚完成时提示买卖双方（D-034）
                    plugin.taskProgress().tellOutcome(player.getUniqueId(), b.buyerTasks());
                    // 卖家在线提示
                    Player seller = plugin.getServer().getPlayer(b.seller());
                    if (seller != null) {
                        plugin.messages().send(seller, "market.sold-notify",
                                Money.format(b.sellerNetCents()));
                        plugin.taskProgress().tellOutcome(seller.getUniqueId(), b.sellerTasks());
                    }
                    DeliveryFlow.pump(plugin);
                }));
    }

    public void doCancel(Player player, long listingId) {
        UUIDBox u = new UUIDBox(player.getUniqueId());
        long now = System.currentTimeMillis();
        plugin.market().cancel(u.uuid, listingId, now)
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(player, r);
                        else plugin.messages().send(player, "error.internal");
                        if (t != null) plugin.getLogger().warning("[market-cancel] " + t);
                        return;
                    }
                    plugin.messages().send(player, "market.cancel-ok");
                    DeliveryFlow.pump(plugin);
                }));
    }

    static final class UUIDBox {
        final java.util.UUID uuid;
        UUIDBox(java.util.UUID uuid) { this.uuid = uuid; }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return SUBS.stream().filter(s -> s.startsWith(args[0].toLowerCase())).sorted().toList();
        }
        return List.of();
    }
}
