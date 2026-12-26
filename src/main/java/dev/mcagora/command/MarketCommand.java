package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.audit.AuditLog;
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
 * 上架：主线程序列化手持物品（宁丢勿刷：先取出物品）→ 队列事务落库；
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
                    int qty = 0; // 缺省 = 手持整组（与 GUI/聊天输入路径一致）
                    if (args.length >= 3) {
                        qty = parseQty(player, args[2]);
                        if (qty < 0) return true;
                    }
                    doListHand(player, args[1], qty);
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
        plugin.prompts().begin(player.getUniqueId(), new Prompts.Prompt(
                Prompts.Type.MARKET_LIST, -1, null, System.currentTimeMillis() + 30_000));
        player.closeInventory();
        plugin.messages().send(player, "market.list-prompt",
                ItemCodec.ItemName.of(hand), hand.getAmount());
    }

    /** 上架执行（命令直接带价，或 Prompts 输入价格回调）。 */
    public void doListHand(Player player, String priceInput, int qtyOverride) {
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
        int qty = Math.max(1, Math.min(hand.getAmount(), qtyOverride <= 0 ? hand.getAmount() : qtyOverride));
        // 主线程先取出物品（序列化后进入托管状态；上架失败原额退回）
        ItemStack listed = hand.clone();
        listed.setAmount(qty);
        byte[] bytes = ItemCodec.encode(plugin, listed);
        String name = ItemCodec.nameOf(listed);
        if (qty >= hand.getAmount()) {
            player.getInventory().setItemInMainHand(null);
        } else {
            hand.setAmount(hand.getAmount() - qty);
            player.getInventory().setItemInMainHand(hand);
        }
        UUIDBox u = new UUIDBox(player.getUniqueId());
        long now = System.currentTimeMillis();
        plugin.market().list(u.uuid, bytes, name, qty, unitPrice, now)
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        // 失败：物品退回背包（放不下进邮箱）
                        giveBackOrMail(plugin, u.uuid, listed);
                        if (r != null && !r.ok) plugin.messages().sendFail(player, r);
                        else plugin.messages().send(player, "error.internal");
                        if (t != null) plugin.getLogger().warning("[market-list] " + t);
                        return;
                    }
                    plugin.messages().send(player, "market.list-ok",
                            ItemCodec.ItemName.of(listed), qty,
                            Money.format(unitPrice), Money.format(unitPrice * qty));
                }));
    }

    /** 上架失败退回：在线且背包能放下就回背包，否则进邮箱/托管（网页上架失败复用）。 */
    public static void giveBackOrMail(McAgoraPlugin plugin, java.util.UUID uuid, ItemStack item) {
        Player p = plugin.getServer().getPlayer(uuid);
        if (p != null && p.isOnline()) {
            var leftover = p.getInventory().addItem(item);
            if (leftover.isEmpty()) return;
        }
        byte[] bytes = ItemCodec.encode(plugin, item);
        long now = System.currentTimeMillis();
        plugin.queue().submitTx(conn -> {
            dev.mcagora.market.DeliveryService.toMailOrEscrow(conn, uuid, bytes,
                    ItemCodec.nameOf(item), item.getAmount(),
                    "MARKET_LIST_FAIL", now, plugin.config().market().mailCapacity());
            return dev.mcagora.util.Result.success(null);
        });
        if (p != null && p.isOnline()) {
            plugin.messages().send(p, "mail.overflow-notice", item.getAmount(),
                    ItemCodec.ItemName.of(item));
        }
    }

    // ---------- 购买 / 取消 ----------

    public void doBuy(Player player, long listingId) {
        UUIDBox u = new UUIDBox(player.getUniqueId());
        long now = System.currentTimeMillis();
        plugin.market().buy(u.uuid, listingId, now)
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
