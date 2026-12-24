package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.gui.ShopGui;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.shop.ShopCatalog;
import dev.mcagora.util.Money;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * /shop（§4.2/§8.4）：GUI 浏览购买 + 命令买/卖。
 * 买：余额扣款与待投递记录同事务 → 主线程投递（失败/满进邮箱）。
 * 卖：主线程清点并移除物品（跳过带 mcagora PDC 的物品）→ 队列入账+审计。
 */
public final class ShopCommand implements TabExecutor {

    private static final Set<String> SUBS = Set.of("buy", "sell");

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
            case "buy" -> {
                if (args.length < 2) {
                    plugin.messages().send(player, "shop.usage");
                    return true;
                }
                int qty = args.length >= 3 ? parseQty(player, args[2]) : 1;
                if (qty <= 0) return true;
                buyDirect(player, args[1], qty);
            }
            case "sell" -> {
                if (args.length < 2) {
                    plugin.messages().send(player, "shop.usage");
                    return true;
                }
                int qty = args.length >= 3 ? parseQty(player, args[2]) : Integer.MAX_VALUE;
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
            if (n <= 0) {
                plugin.messages().send(player, "shop.invalid-qty");
                return -1;
            }
            return Math.min(64 * 8, n);
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "shop.invalid-qty");
            return -1;
        }
    }

    // ---------- 购买 ----------

    /** 购买入口（命令与 GUI 共用）；特殊物品按 id 优先匹配（限量事务内扣减）。 */
    public void buyDirect(Player player, String matName, int qty) {
        // 特殊物品（§6）：按目录 id 匹配
        var special = plugin.specialCatalog().entry(matName.toLowerCase(java.util.Locale.ROOT));
        if (special != null) {
            long now = System.currentTimeMillis();
            var uuid = player.getUniqueId();
            plugin.specials().buy(uuid, special.id(), qty, now)
                    .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                        if (t != null || r == null || !r.ok) {
                            if (r != null && !r.ok) plugin.messages().sendFail(player, r);
                            else plugin.messages().send(player, "error.internal");
                            if (t != null) plugin.getLogger().warning("[special-buy] " + t);
                            return;
                        }
                        plugin.messages().send(player, "special.buy-ok", special.name(),
                                qty, Money.format(r.value.costCents()));
                        dev.mcagora.market.DeliveryFlow.pump(plugin);
                    }));
            return;
        }
        ShopCatalog.Entry entry = resolveEntry(player, matName);
        if (entry == null) return;
        long cost = entry.buyCents() * qty;
        var acc = plugin.cache().account(player.getUniqueId());
        long balance = acc == null ? 0 : acc.balanceCents();
        if (balance < cost) {
            plugin.messages().send(player, "shop.insufficient", Money.format(cost),
                    Money.format(balance));
            return;
        }
        long now = System.currentTimeMillis();
        UUIDPlaceholder u = new UUIDPlaceholder(player.getUniqueId());
        plugin.queue().submitTx(conn -> {
            if (!dev.mcagora.economy.Ledger.tryWithdraw(conn, u.uuid, cost)) {
                return dev.mcagora.util.Result.fail("shop.insufficient",
                        Money.format(cost), Money.format(
                                dev.mcagora.economy.Ledger.balanceOf(conn, u.uuid)));
            }
            ItemStack template = new ItemStack(entry.material(), 1);
            dev.mcagora.market.DeliveryService.enqueue(conn, u.uuid,
                    dev.mcagora.market.ItemCodec.encode(plugin, template),
                    dev.mcagora.market.ItemCodec.nameOf(template), qty,
                    DeliveryService.REASON_SHOP, now);
            dev.mcagora.audit.AuditLog.write(conn, now, dev.mcagora.util.Ids.fmt(u.uuid),
                    dev.mcagora.audit.AuditLog.SHOP_BUY, cost, entry.material().name(),
                    "qty=" + qty);
            return dev.mcagora.util.Result.success(null);
        }).whenComplete((r, t) -> plugin.scheduler().sync(() -> {
            if (t != null || r == null || !r.ok) {
                if (r != null && !r.ok) plugin.messages().sendFail(player, r);
                else plugin.messages().send(player, "error.internal");
                if (t != null) plugin.getLogger().warning("[shop-buy] " + t);
                return;
            }
            plugin.messages().send(player, "shop.buy-ok", qty,
                    dev.mcagora.market.ItemCodec.ItemName.of(entry.material()), Money.format(cost));
            dev.mcagora.market.DeliveryFlow.pump(plugin);
        }));
    }

    // ---------- 出售 ----------

    private void doSell(Player player, String matName, int wantQty) {
        ShopCatalog.Entry entry;
        if (matName.equalsIgnoreCase("hand")) {
            ItemStack hand = player.getInventory().getItemInMainHand();
            if (hand.getType().isAir()) {
                plugin.messages().send(player, "shop.hand-empty");
                return;
            }
            entry = resolveEntry(player, hand.getType().name());
            if (entry == null) return;
        } else {
            entry = resolveEntry(player, matName);
            if (entry == null) return;
        }
        if (!entry.sellable()) {
            plugin.messages().send(player, "shop.not-sellable",
                    dev.mcagora.market.ItemCodec.ItemName.of(entry.material()));
            return;
        }
        long sellUnit = entry.sellCents(plugin.config().market().shopSellRate());
        // 主线程清点并移除（带 mcagora PDC 的物品不算：金币/特殊物品不可卖给商店，D-017）
        int have = 0;
        ItemStack[] storage = player.getInventory().getStorageContents();
        for (ItemStack item : storage) {
            if (item != null && item.getType() == entry.material() && !hasMcAgoraPdc(item)) {
                have += item.getAmount();
            }
        }
        int qty = Math.min(have, wantQty);
        if (qty <= 0) {
            plugin.messages().send(player, "shop.none-to-sell",
                    dev.mcagora.market.ItemCodec.ItemName.of(entry.material()));
            return;
        }
        int removed = 0;
        for (int i = 0; i < storage.length && removed < qty; i++) {
            ItemStack item = storage[i];
            if (item == null || item.getType() != entry.material() || hasMcAgoraPdc(item)) continue;
            int take = Math.min(item.getAmount(), qty - removed);
            removed += take;
            if (take >= item.getAmount()) {
                player.getInventory().setItem(i, null);
            } else {
                item.setAmount(item.getAmount() - take);
                player.getInventory().setItem(i, item);
            }
        }
        long income = sellUnit * removed;
        final int removedF = removed;
        final long incomeF = income;
        long now = System.currentTimeMillis();
        UUIDPlaceholder u = new UUIDPlaceholder(player.getUniqueId());
        plugin.queue().submitTx(conn -> {
            dev.mcagora.economy.Ledger.addBalance(conn, u.uuid, incomeF);
            dev.mcagora.audit.AuditLog.write(conn, now, dev.mcagora.util.Ids.fmt(u.uuid),
                    dev.mcagora.audit.AuditLog.SHOP_SELL, incomeF, entry.material().name(),
                    "qty=" + removedF + " unit=" + sellUnit);
            return dev.mcagora.util.Result.success(
                    dev.mcagora.economy.Ledger.balanceOf(conn, u.uuid));
        }).whenComplete((r, t) -> plugin.scheduler().sync(() -> {
            if (t != null || r == null || !r.ok) {
                // 极端：入账失败，原额退还物品（宁丢勿刷方向的最小补偿）
                if (removedF > 0) {
                    var back = new ItemStack(entry.material(), removedF);
                    player.getInventory().addItem(back);
                }
                plugin.messages().send(player, "error.internal");
                if (t != null) plugin.getLogger().warning("[shop-sell] " + t);
                return;
            }
            long newBalance = r.value == null ? 0 : (Long) r.value;
            var acc = plugin.cache().account(u.uuid);
            if (acc != null) {
                plugin.cache().putAccount(new dev.mcagora.cache.Views.AccountView(
                        u.uuid, acc.name(), newBalance, acc.lastSeen()));
            }
            plugin.messages().send(player, "shop.sell-ok", removedF,
                    dev.mcagora.market.ItemCodec.ItemName.of(entry.material()),
                    Money.format(incomeF), Money.format(newBalance));
        }));
    }

    /** 带 mcagora 命名空间 PDC 的物品不可卖给商店（金币/特殊物品防伪）。 */
    public static boolean hasMcAgoraPdc(ItemStack item) {
        if (!item.hasItemMeta()) return false;
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        for (NamespacedKey key : pdc.getKeys()) {
            if ("mcagora".equals(key.getNamespace())) return true;
        }
        return false;
    }

    private ShopCatalog.Entry resolveEntry(Player player, String matName) {
        Material mat = Material.matchMaterial(matName);
        if (mat == null) {
            plugin.messages().send(player, "shop.unknown-item", matName);
            return null;
        }
        ShopCatalog.Entry entry = catalog.get().entry(mat);
        if (entry == null) {
            plugin.messages().send(player, "shop.unknown-item", matName);
            return null;
        }
        return entry;
    }

    /** onCommand 内的临时 UUID 载体（lambda 捕获要求 effectively final）。 */
    private static final class UUIDPlaceholder {
        final java.util.UUID uuid;
        UUIDPlaceholder(java.util.UUID uuid) { this.uuid = uuid; }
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
