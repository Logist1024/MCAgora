package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.shop.ShopCatalog;
import dev.mcagora.util.Money;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;


import java.util.ArrayList;
import java.util.List;

/**
 * 商店 GUI（§4.2）：分类页 → 商品页（点击购买 1 件；潜行+点击购买 16 件）。
 * 底部按钮出售主手一件，和命令、网页使用相同的校验与结算。
 */
public final class ShopGui {

    private final McAgoraPlugin plugin;

    public ShopGui(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- Holder ----------

    public static final class ShopHolder extends MenuHolder {
        private final McAgoraPlugin plugin;
        public final String category; // null = 分类页
        public final int page;

        public ShopHolder(McAgoraPlugin plugin, String category, int page) {
            this.plugin = plugin;
            this.category = category;
            this.page = page;
        }

        @Override
        public void handleClick(Player player, InventoryClickEvent event, String action) {
            plugin.shopGui().route(player, this, event, action);
        }
    }

    // ---------- 打开 ----------

    public void open(Player viewer, String category, int page) {
        if (category == null) {
            openCategories(viewer);
        } else {
            openItems(viewer, category, page);
        }
    }

    private void openCategories(Player viewer) {
        ShopHolder holder = new ShopHolder(plugin, null, 0);
        Inventory inv = Bukkit.createInventory(holder, 27, color("&8系统商店 &7- 分类"));
        holder.bindInventory(inv);
        int slot = 10;
        for (String cat : plugin.shopCatalog().categories()) {
            if (slot > 16) break;
            inv.setItem(slot++, MenuHolder.button(plugin, new ItemStack(Material.BOOKSHELF),
                    "cat:" + cat, color("&6" + cat), List.of(color("&7点击浏览商品"))));
        }
        inv.setItem(22, MenuHolder.button(plugin, new ItemStack(Material.BARRIER), "close",
                color("&c关闭"), List.of()));
        viewer.openInventory(inv);
    }

    private void openItems(Player viewer, String category, int page) {
        List<ShopCatalog.Entry> entries = plugin.shopCatalog().entriesOf(category);
        int perPage = 45;
        int pages = Math.max(1, (entries.size() + perPage - 1) / perPage);
        page = Math.max(0, Math.min(page, pages - 1));
        ShopHolder holder = new ShopHolder(plugin, category, page);
        Inventory inv = Bukkit.createInventory(holder, 54,
                color("&8系统商店 &7- &6" + category + " &7(" + (page + 1) + "/" + pages + ")"));
        holder.bindInventory(inv);

        double rate = plugin.config().market().shopSellRate();
        int from = page * perPage;
        for (int i = 0; i < perPage && from + i < entries.size(); i++) {
            ShopCatalog.Entry e = entries.get(from + i);
            long sell = e.sellCents(rate);
            List<String> lore = new ArrayList<>();
            lore.add(color("&7买价：&e" + Money.format(e.buyCents())));
            lore.add(color(e.sellable()
                    ? "&7卖价：&e" + Money.format(sell) + " &7(60% 规则)"
                    : "&c不可出售给商店"));
            lore.add(color("&e点击购买 1 件 &7| 潜行点击 &e16 件"));
            // 原版商品不写显示名，客户端按本地语言显示商品名（D-029）
            inv.setItem(i, MenuHolder.button(plugin, new ItemStack(e.material()),
                    "buy:" + e.material().name() + ":" + e.buyCents(), null, lore));
        }
        inv.setItem(45, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "back",
                color("&7分类"), List.of()));
        if (page > 0) {
            inv.setItem(47, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "prev",
                    color("&7上一页"), List.of()));
        }
        var hand = viewer.getInventory().getItemInMainHand();
        var offer = plugin.shopCatalog().entry(hand.getType());
        if (offer != null && offer.sellable() && !hand.hasItemMeta()) {
            var selected = dev.mcagora.shop.ShopSellOps.snapshot(plugin, viewer.getInventory().getHeldItemSlot(), hand);
            long unit = offer.sellCents(rate);
            inv.setItem(49, MenuHolder.button(plugin, new ItemStack(hand.getType()),
                    "sell:" + dev.mcagora.shop.ShopSellOps.version(selected) + ":" + unit, null,
                    List.of(color("&e点击出售主手 1 件，收入 " + Money.format(unit) + " 金币"))));
        }
        if (page + 1 < pages) {
            inv.setItem(51, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "next",
                    color("&7下一页"), List.of()));
        }
        inv.setItem(53, MenuHolder.button(plugin, new ItemStack(Material.BARRIER), "close",
                color("&c关闭"), List.of()));
        viewer.openInventory(inv);
    }

    // ---------- 路由 ----------

    private void route(Player player, ShopHolder holder, InventoryClickEvent event, String action) {
        String a = action == null ? "" : action;
        switch (a) {
            case "" -> { }
            case "close" -> player.closeInventory();
            case "back" -> open(player, null, 0);
            case "prev" -> open(player, holder.category, holder.page - 1);
            case "next" -> open(player, holder.category, holder.page + 1);
            default -> {
                if (a.startsWith("cat:")) {
                    open(player, a.substring(4), 0);
                } else if (a.startsWith("buy:")) {
                    String[] parts = a.split(":");
                    Material mat = Material.matchMaterial(parts[1]);
                    if (mat == null) return;
                    int qty = event.isShiftClick() ? 16 : 1;
                    player.closeInventory();
                    plugin.shopCommand().buyDirect(player, mat.name(), qty, Long.parseLong(parts[2]));
                } else if (a.startsWith("sell:")) {
                    var hand = player.getInventory().getItemInMainHand();
                    var selected = dev.mcagora.shop.ShopSellOps.snapshot(plugin, player.getInventory().getHeldItemSlot(), hand);
                    var entry = plugin.shopCatalog().entry(hand.getType());
                    if (selected == null || entry == null || !a.equals("sell:" + dev.mcagora.shop.ShopSellOps.version(selected)
                            + ":" + entry.sellCents(plugin.config().market().shopSellRate()))) {
                        plugin.messages().send(player, "asset.changed");
                        return;
                    }
                    player.closeInventory();
                    plugin.shopCommand().doSell(player, "hand", 1);
                }
            }
        }
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
