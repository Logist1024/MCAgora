package dev.mcagora.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.UUID;

/** GUI 容器：标识屏幕类型与上下文，供点击路由。inventory 由 createInventory 后回填。 */
public final class GuildMenuHolder implements InventoryHolder {

    public enum Screen { MAIN, MEMBER, CONFIRM }

    public final Screen screen;
    public final int guildId;
    public final UUID target;
    public final int page;

    private Inventory inventory;

    public GuildMenuHolder(Screen screen, int guildId, UUID target, int page) {
        this.screen = screen;
        this.guildId = guildId;
        this.target = target;
        this.page = page;
    }

    void bindInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    public static ItemStack button(Plugin plugin, ItemStack item, String action,
                                   String name, List<String> lore) {
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        meta.getPersistentDataContainer().set(new NamespacedKey(plugin, "gui_action"),
                PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    public static String actionOf(Plugin plugin, ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer()
                .get(new NamespacedKey(plugin, "gui_action"), PersistentDataType.STRING);
    }
}
