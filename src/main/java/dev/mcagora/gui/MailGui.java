package dev.mcagora.gui;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.market.ItemCodec;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/**
 * 离线邮箱 GUI（§4.6）：36 格 + 全部领取。点击领取单件（主线程发放，溢出回邮箱）。
 */
public final class MailGui {

    private final McAgoraPlugin plugin;

    public MailGui(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    public static final class MailHolder extends MenuHolder {
        private final McAgoraPlugin plugin;

        public MailHolder(McAgoraPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public void handleClick(Player player, InventoryClickEvent event, String action) {
            plugin.mailGui().route(player, this, event, action);
        }
    }

    public void open(Player viewer) {
        MailHolder holder = new MailHolder(plugin);
        Inventory inv = Bukkit.createInventory(holder, 54, color("&8离线邮箱 &7（点击领取）"));
        holder.bindInventory(inv);
        plugin.delivery().mailOf(viewer.getUniqueId()).whenComplete((rows, t) ->
                plugin.scheduler().sync(() -> {
                    if (!viewer.isOnline() || viewer.getOpenInventory().getTopInventory().getHolder() != holder) return;
                    if (t != null) {
                        plugin.messages().send(viewer, "error.internal");
                        return;
                    }
                    int i = 0;
                    for (DeliveryService.ItemRow row : rows) {
                        if (i >= 45) break;
                        ItemStack item = ItemCodec.decode(plugin, row.itemBytes());
                        // 原版物品不写显示名，客户端按本地语言显示（D-029）；损坏记录用屏障方块占位
                        String name = null;
                        if (item == null) {
                            item = new ItemStack(Material.BARRIER);
                            name = color("&c物品记录损坏 #" + row.id());
                        } else if (row.quantity() > 1) {
                            // 新版 bytes 为单件模板；多件在图标上展示数量（最多一组），lore 仍写实际数量。
                            item.setAmount(Math.min(row.quantity(), Math.max(1, item.getMaxStackSize())));
                        }
                        List<String> lore;
                        if (row.quantity() > 1) {
                            lore = List.of(color("&7数量：&e" + row.quantity()),
                                    color("&7来源：" + reason(row.reason())),
                                    color("&e点击领取"));
                        } else {
                            lore = List.of(color("&7来源：" + reason(row.reason())),
                                    color("&e点击领取"));
                        }
                        inv.setItem(i, MenuHolder.button(plugin, item,
                                "claim:" + row.id(), name, lore));
                        i++;
                    }
                    inv.setItem(45,
                            MenuHolder.button(plugin, new ItemStack(Material.LIME_CONCRETE),
                                    "claim_all", color("&a全部领取"),
                                    List.of(color("&7共 " + rows.size() + " 件"))));
                    inv.setItem(53, MenuHolder.button(plugin, new ItemStack(Material.BARRIER),
                            "close", color("&c关闭"), List.of()));
                }));
        // 占位关闭按钮先放好，行内容异步填充
        inv.setItem(53, MenuHolder.button(plugin, new ItemStack(Material.BARRIER),
                "close", color("&c关闭"), List.of()));
        viewer.openInventory(inv);
    }

    private String reason(String code) {
        return code.startsWith(DeliveryService.REASON_MARKET_RETURN) ? "市场退还"
                : code.equals("TRADE_RETURN") ? "交易退还"
                : DeliveryService.REASON_MARKET_PURCHASE.equals(code) ? "市场购买"
                : DeliveryService.REASON_SHOP.equals(code) ? "商店购买"
                : code.contains("OFFLINE") ? "离线投递"
                : code.contains("INVENTORY_FULL") ? "背包满转存" : "物品投递";
    }

    private void route(Player player, MailHolder holder, InventoryClickEvent event, String action) {
        String a = action == null ? "" : action;
        switch (a) {
            case "close" -> player.closeInventory();
            case "claim_all" -> {
                player.closeInventory();
                plugin.mailCommand().doClaimAll(player);
            }
            default -> {
                if (a.startsWith("claim:")) {
                    try {
                        long id = Long.parseLong(a.substring(6));
                        player.closeInventory();
                        plugin.mailCommand().doClaim(player, id);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
