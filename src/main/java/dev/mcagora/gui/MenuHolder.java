package dev.mcagora.gui;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.List;

/**
 * 通用箱子 GUI 基座（Phase 2 抽取；公会/地图/商店/市场/邮箱/任务全部 GUI 复用，点击只经 MenuListener 单一路由）。
 * 子类实现 handleClick 做点击路由；按钮动作经 PDC 键 "gui_action" 标识。
 */
public abstract class MenuHolder implements InventoryHolder {

    private Inventory inventory;

    void bindInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    /** 点击路由（主线程调用；action 可为 null = 无动作物品）。 */
    public abstract void handleClick(Player player, InventoryClickEvent event, String action);

    /**
     * 通用按钮：写入动作 PDC。name 传 null 表示不写显示名、保留物品自己的名字
     * （原版物品由客户端按本地语言显示，D-029）。
     */
    public static ItemStack button(Plugin plugin, ItemStack item, String action,
                                   String name, List<String> lore) {
        ItemMeta meta = item.getItemMeta();
        if (name != null) meta.setDisplayName(name);
        meta.setLore(lore);
        meta.getPersistentDataContainer().set(new NamespacedKey(plugin, "gui_action"),
                PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    /** 读取动作 PDC（无动作返回 null）。 */
    public static String actionOf(Plugin plugin, ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer()
                .get(new NamespacedKey(plugin, "gui_action"), PersistentDataType.STRING);
    }
}
