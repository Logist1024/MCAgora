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
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * 商店 GUI（§4.2）：分类页 → 商品页（点击购买 1 件；潜行+点击购买 16 件）。
 * 出售走 /shop sell 命令（GUI 底部按钮提示）。写操作经 ShopCommand 服务入口。
 */
public final class ShopGui {

    private final McAgoraPlugin plugin;

    public ShopGui(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- Holder ----------

    public static final class ShopHolder extends MenuHolder {
        public final String category; // null = 分类页
        public final int page;

        public ShopHolder(String category, int page) {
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
        ShopHolder holder = new ShopHolder(null, 0);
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
        ShopHolder holder = new ShopHolder(category, page);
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
            inv.setItem(i, MenuHolder.button(plugin, new ItemStack(e.material()),
                    "buy:" + e.material().name(), name(e.material()), lore));
        }
        inv.setItem(45, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "back",
                color("&7分类"), List.of()));
        if (page > 0) {
            inv.setItem(47, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "prev",
                    color("&7上一页"), List.of()));
        }
        inv.setItem(49, MenuHolder.button(plugin, new ItemStack(Material.GOLD_NUGGET), "sellhint",
                color("&e出售物品？"), List.of(color("&7命令：&f/shop sell <物品|hand> [数量]"),
                        color("&7或直接 &f/shop sell hand"))));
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
            case "sellhint" -> player.closeInventory();
            default -> {
                if (a.startsWith("cat:")) {
                    open(player, a.substring(4), 0);
                } else if (a.startsWith("buy:")) {
                    Material mat = Material.matchMaterial(a.substring(4));
                    if (mat == null) return;
                    int qty = event.isShiftClick() ? 16 : 1;
                    player.closeInventory();
                    plugin.shopCommand().buyDirect(player, mat.name(), qty);
                }
            }
        }
    }

    private ItemStack name(Material mat) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color("&f" + dev.mcagora.market.ItemCodec.friendly(mat)));
        item.setItemMeta(meta);
        return item;
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
