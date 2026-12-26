package dev.mcagora.shop;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;

/**
 * 商店出售的背包操作原语（主线程调用）：清点/移除“可卖”物品。
 * 由 /shop sell 命令与网页 /api/shop/sell 共用，避免两处各写一套导致行为分叉。
 * 可卖 = 同材质且不带 mcagora 命名空间 PDC（金币/特殊物品不可卖给商店，D-017）。
 */
public final class ShopSellOps {

    private ShopSellOps() {}

    /** 带 mcagora 命名空间 PDC 的物品不可卖给商店（金币/特殊物品防伪）。 */
    public static boolean hasMcAgoraPdc(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        for (NamespacedKey key : pdc.getKeys()) {
            if ("mcagora".equals(key.getNamespace())) return true;
        }
        return false;
    }

    /** 主背包（storage 0..35）中该材质的可卖数量。 */
    public static int countSellable(Player player, Material material) {
        int have = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item != null && item.getType() == material && !hasMcAgoraPdc(item)) {
                have += item.getAmount();
            }
        }
        return have;
    }

    /** 从主背包移除至多 qty 个可卖物品，返回实际移除数量。 */
    public static int removeSellable(Player player, Material material, int qty) {
        ItemStack[] storage = player.getInventory().getStorageContents();
        int removed = 0;
        for (int i = 0; i < storage.length && removed < qty; i++) {
            ItemStack item = storage[i];
            if (item == null || item.getType() != material || hasMcAgoraPdc(item)) continue;
            int take = Math.min(item.getAmount(), qty - removed);
            removed += take;
            if (take >= item.getAmount()) {
                player.getInventory().setItem(i, null);
            } else {
                item.setAmount(item.getAmount() - take);
                player.getInventory().setItem(i, item);
            }
        }
        return removed;
    }
}
