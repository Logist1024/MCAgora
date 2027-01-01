package dev.mcagora.gui;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;

/** One container per frame. MenuListener cancels inventory movement before dispatch. */
public final class PreviewWindow extends MenuHolder {
    @FunctionalInterface
    public interface Handler {
        void click(Player player, PreviewWindow window, int slot);
    }

    private final Handler handler;
    private boolean pending;

    public PreviewWindow(String title, Handler handler) {
        this.handler = handler;
        bindInventory(Bukkit.createInventory(this, 54, title));
    }

    @Override
    public void handleClick(Player player, InventoryClickEvent event, String action) {
        if (pending || event.getClick() != ClickType.LEFT || action == null || action.isEmpty()) return;
        pending = true;
        handler.click(player, this, event.getRawSlot());
    }
}
