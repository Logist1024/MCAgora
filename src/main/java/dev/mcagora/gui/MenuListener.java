package dev.mcagora.gui;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.plugin.Plugin;

/**
 * 通用 GUI 点击监听：凡顶部界面 holder 是 MenuHolder 子类即整体取消移动，
 * 顶部界面内的点击转交 holder.handleClick 路由（全部写操作仍走服务层串行队列）。
 */
public final class MenuListener implements Listener {

    private final Plugin plugin;

    public MenuListener(Plugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player player)) return;
        // 只响应点在顶部界面内的点击（点背包仅取消，不触发动作）
        if (e.getClickedInventory() == null || e.getCurrentItem() == null) return;
        if (!(e.getClickedInventory().getHolder() instanceof MenuHolder)) return;
        holder.handleClick(player, e, MenuHolder.actionOf(plugin, e.getCurrentItem()));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof MenuHolder) {
            e.setCancelled(true);
        }
    }
}
