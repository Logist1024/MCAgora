package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.market.ItemCodec;
import dev.mcagora.market.ListingView;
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
 * 市场 GUI（§4.3）：浏览 ACTIVE 挂单（点击→确认购买）、我的挂单（取消）、
 * 手持物品上架入口。上架单价经聊天输入（Prompts）。
 */
public final class MarketGui {

    private final McAgoraPlugin plugin;

    public MarketGui(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- Holder ----------

    public static final class MarketHolder extends MenuHolder {
        public enum Screen { BROWSE, MINE, CONFIRM }
        private final McAgoraPlugin plugin;
        public final Screen screen;
        public final int page;
        public final long listingId;

        public MarketHolder(McAgoraPlugin plugin, Screen screen, int page, long listingId) {
            this.plugin = plugin;
            this.screen = screen;
            this.page = page;
            this.listingId = listingId;
        }

        @Override
        public void handleClick(Player player, InventoryClickEvent event, String action) {
            plugin.marketGui().route(player, this, event, action);
        }
    }

    // ---------- 浏览 ----------

    public void openBrowse(Player viewer, int page) {
        List<ListingView> listings = plugin.market().activeListings();
        int perPage = 45;
        int pages = Math.max(1, (listings.size() + perPage - 1) / perPage);
        page = Math.max(0, Math.min(page, pages - 1));
        MarketHolder holder = new MarketHolder(plugin, MarketHolder.Screen.BROWSE, page, -1);
        Inventory inv = Bukkit.createInventory(holder, 54,
                color("&8玩家市场 &7(" + (page + 1) + "/" + pages + ") 共 " + listings.size() + " 件"));
        holder.bindInventory(inv);

        int from = page * perPage;
        for (int i = 0; i < perPage && from + i < listings.size(); i++) {
            ListingView v = listings.get(from + i);
            List<String> lore = new ArrayList<>();
            lore.add(color("&7卖家：&f" + v.sellerName()));
            lore.add(color("&7单价：&e" + Money.format(v.unitPriceCents())
                    + " &7× " + v.quantity() + " = &6" + Money.format(v.totalCents())));
            lore.add(color("&7编号：#" + v.id()));
            lore.add(color("&e点击购买"));
            inv.setItem(i, listingButton(v, "buy:" + v.id(), lore));
        }
        fillNav(inv, holder, pages);
        viewer.openInventory(inv);
    }

    /** 我的挂单。 */
    public void openMine(Player viewer, int page) {
        List<ListingView> mine = plugin.market().listingsOf(viewer.getUniqueId());
        int perPage = 45;
        int pages = Math.max(1, (mine.size() + perPage - 1) / perPage);
        page = Math.max(0, Math.min(page, pages - 1));
        MarketHolder holder = new MarketHolder(plugin, MarketHolder.Screen.MINE, page, -1);
        Inventory inv = Bukkit.createInventory(holder, 54,
                color("&8我的挂单 &7(" + (page + 1) + "/" + pages + ") 共 " + mine.size() + "/10"));
        holder.bindInventory(inv);
        int from = page * perPage;
        for (int i = 0; i < perPage && from + i < mine.size(); i++) {
            ListingView v = mine.get(from + i);
            inv.setItem(i, listingButton(v, "cancel:" + v.id(),
                    List.of(color("&7单价：&e" + Money.format(v.unitPriceCents()) + " × " + v.quantity()),
                            color("&7编号：#" + v.id()), color("&c点击取消（免费，按统一投递退回）"))));
        }
        fillNav(inv, holder, pages);
        viewer.openInventory(inv);
    }

    /** 购买确认屏。 */
    public void openConfirm(Player viewer, long listingId) {
        ListingView v = plugin.market().activeListings().stream()
                .filter(l -> l.id() == listingId).findFirst().orElse(null);
        if (v == null) {
            plugin.messages().send(viewer, "market.not-active");
            openBrowse(viewer, 0);
            return;
        }
        MarketHolder holder = new MarketHolder(plugin, MarketHolder.Screen.CONFIRM, 0, listingId);
        Inventory inv = Bukkit.createInventory(holder, 27,
                color("&8确认购买 &7#" + listingId));
        holder.bindInventory(inv);
        inv.setItem(4, listingButton(v, "noop",
                List.of(color("&7卖家：&f" + v.sellerName()),
                        color("&7总价：&6" + Money.format(v.totalCents())
                                + " &7(" + Money.format(v.unitPriceCents()) + " × " + v.quantity() + ")"),
                        color("&7含基础税 " + taxRateText() + " 由卖家承担；到货进背包/邮箱"))));
        inv.setItem(11, MenuHolder.button(plugin, new ItemStack(Material.LIME_CONCRETE),
                "confirm_buy", color("&a确认购买"), List.of(color("&7将立即从余额扣除"))));
        inv.setItem(15, MenuHolder.button(plugin, new ItemStack(Material.RED_CONCRETE),
                "back", color("&c取消"), List.of()));
        viewer.openInventory(inv);
    }

    private void fillNav(Inventory inv, MarketHolder holder, int pages) {
        boolean browse = holder.screen == MarketHolder.Screen.BROWSE;
        inv.setItem(45, MenuHolder.button(plugin, new ItemStack(Material.ARROW),
                "toggle", color(browse ? "&e我的挂单" : "&a浏览市场"), List.of()));
        if (holder.page > 0) {
            inv.setItem(47, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "prev",
                    color("&7上一页"), List.of()));
        }
        inv.setItem(49, MenuHolder.button(plugin, new ItemStack(Material.NETHERITE_HOE),
                "list_hand", color("&6上架手持物品"),
                List.of(color("&7手持物品后点击，输入单价即可上架（默认整组）"),
                        color("&7上架免费；48 小时未售自动下架退还"))));
        if (holder.page + 1 < pages) {
            inv.setItem(51, MenuHolder.button(plugin, new ItemStack(Material.ARROW), "next",
                    color("&7下一页"), List.of()));
        }
        inv.setItem(53, MenuHolder.button(plugin, new ItemStack(Material.BARRIER), "close",
                color("&c关闭"), List.of()));
    }

    /** 基础税率展示（配置 market.base-tax，如 50‰ → 5%）。 */
    private String taxRateText() {
        return java.math.BigDecimal.valueOf(plugin.config().market().baseTaxPermille())
                .movePointLeft(1).stripTrailingZeros().toPlainString() + "%";
    }

    /**
     * 挂单展示按钮：原版物品不写显示名，客户端按本地语言显示（D-029）；记录损坏时用屏障方块占位。
     */
    private ItemStack listingButton(ListingView v, String action, List<String> lore) {
        ItemStack item = ItemCodec.decode(plugin, v.itemBytes());
        String name = null;
        if (item == null) {
            item = new ItemStack(Material.BARRIER);
            name = color("&c物品记录损坏 #" + v.id());
        } else if (v.quantity() > 1) {
            // 展示数量；投递数量始终由 quantity 字段决定，不改变 bytes 的单件契约。
            item.setAmount(Math.min(v.quantity(), Math.max(1, item.getMaxStackSize())));
        }
        return MenuHolder.button(plugin, item, action, name, lore);
    }

    // ---------- 路由 ----------

    private void route(Player player, MarketHolder holder, InventoryClickEvent event, String action) {
        String a = action == null ? "" : action;
        switch (holder.screen) {
            case BROWSE, MINE -> {
                switch (a) {
                    case "close" -> player.closeInventory();
                    case "toggle" -> {
                        if (holder.screen == MarketHolder.Screen.BROWSE) openMine(player, 0);
                        else openBrowse(player, 0);
                    }
                    case "prev" -> {
                        if (holder.screen == MarketHolder.Screen.BROWSE) openBrowse(player, holder.page - 1);
                        else openMine(player, holder.page - 1);
                    }
                    case "next" -> {
                        if (holder.screen == MarketHolder.Screen.BROWSE) openBrowse(player, holder.page + 1);
                        else openMine(player, holder.page + 1);
                    }
                    case "list_hand" -> {
                        player.closeInventory();
                        plugin.marketCommand().beginListPrompt(player);
                    }
                    default -> {
                        if (a.startsWith("buy:")) {
                            try {
                                openConfirm(player, Long.parseLong(a.substring(4)));
                            } catch (NumberFormatException ignored) {
                            }
                        } else if (a.startsWith("cancel:")) {
                            try {
                                player.closeInventory();
                                plugin.marketCommand().doCancel(player, Long.parseLong(a.substring(7)));
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            }
            case CONFIRM -> {
                switch (a) {
                    case "back" -> openBrowse(player, 0);
                    case "confirm_buy" -> {
                        player.closeInventory();
                        plugin.marketCommand().doBuy(player, holder.listingId);
                    }
                    default -> { }
                }
            }
        }
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
