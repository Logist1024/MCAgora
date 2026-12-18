package dev.mcagora.economy;

import dev.mcagora.config.PluginConfig;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 自定义"金币"物品（§4.4/§8.3）：非原版金锭的独立材质 + 自定义模型数据
 * + PDC 防伪标识。**只有带 PDC 键的物品才是金币**——存取只认 PDC，
 * 玩家改名的原版金粒/金锭一律不算，杜绝仿制。
 * PDC 值为面额（分），Phase 1 恒为 100（1 金币），预留大面额扩展（§8.3）。
 */
public final class CoinItem {

    public static final long FACE_VALUE_CENTS = 100L;

    private final Plugin plugin;
    private final NamespacedKey faceKey;
    private final Supplier<PluginConfig> config;

    public CoinItem(Plugin plugin, Supplier<PluginConfig> config) {
        this.plugin = plugin;
        this.faceKey = new NamespacedKey(plugin, "coin_face");
        this.config = config;
    }

    public ItemStack create(int amount) {
        ItemStack item = new ItemStack(config.get().coinMaterial(), amount);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(config.get().coinName()));
        List<String> lore = new ArrayList<>();
        for (String line : config.get().coinLore()) {
            lore.add(color(line));
        }
        meta.setLore(lore);
        meta.setCustomModelData(config.get().coinCustomModelData());
        meta.getPersistentDataContainer().set(faceKey, PersistentDataType.LONG, FACE_VALUE_CENTS);
        item.setItemMeta(meta);
        return item;
    }

    public boolean isCoin(ItemStack item) {
        if (item == null || item.getType() != config.get().coinMaterial() || !item.hasItemMeta()) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer().has(faceKey, PersistentDataType.LONG);
    }

    /** 背包内金币总枚数。 */
    public int countCoins(PlayerInventory inv) {
        int total = 0;
        for (ItemStack item : inv.getStorageContents()) {
            if (isCoin(item)) total += item.getAmount();
        }
        return total;
    }

    /** 从背包移除 n 枚金币；返回实际移除数（调用方应保证 n ≤ countCoins）。 */
    public int takeCoins(PlayerInventory inv, int n) {
        int remaining = n;
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && remaining > 0; i++) {
            ItemStack item = contents[i];
            if (!isCoin(item)) continue;
            int take = Math.min(item.getAmount(), remaining);
            remaining -= take;
            if (take >= item.getAmount()) {
                inv.setItem(i, null);
            } else {
                item.setAmount(item.getAmount() - take);
                inv.setItem(i, item);
            }
        }
        return n - remaining;
    }

    /** 发放 n 枚金币；返回放不下的剩余枚数（由调用方补偿退回余额）。 */
    public int giveCoins(PlayerInventory inv, int n) {
        ItemStack stack = create(n);
        var leftover = inv.addItem(stack);
        int left = 0;
        for (ItemStack l : leftover.values()) {
            left += l.getAmount();
        }
        return left;
    }

    /** 背包还能容纳多少枚金币（同材质金币堆叠剩余空间 + 空位），提现前预检。 */
    public int freeCoinCapacity(PlayerInventory inv) {
        int perStack = config.get().coinMaterial().getMaxStackSize();
        int capacity = 0;
        for (ItemStack item : inv.getStorageContents()) {
            if (item == null || item.getType().isAir()) {
                capacity += perStack;
            } else if (isCoin(item)) {
                capacity += item.getMaxStackSize() - item.getAmount();
            }
        }
        return capacity;
    }

    private String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }
}
