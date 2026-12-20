package com.mcagora.economy;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

/**
 * 金币物品（§4.4 / §8.3）：自定义物品「金币」（自定义模型数据，非原版金锭）。
 *
 * <p>防伪与识别：除 CustomModelData 与展示名外，叠加 {@link PersistentDataType#BYTE PersistentDataContainer}
 * 标记（mcagora:coin=1）——仅改名字的赝品不会被识别为金币。</p>
 *
 * <p><b>线程约定</b>：背包操作必须在主线程（Bukkit 约束）；本类只提供纯物品工具，
 * 调用方负责线程。</p>
 */
public final class CoinItem {

    private final Material material;
    private final String displayName;
    private final int customModelData;
    private final double exchangeRate;
    private final NamespacedKey coinKey;

    public CoinItem(Material material, String displayName, int customModelData,
                    double exchangeRate, org.bukkit.plugin.Plugin plugin) {
        this.material = material;
        this.displayName = displayName;
        this.customModelData = customModelData;
        this.exchangeRate = exchangeRate;
        this.coinKey = new NamespacedKey(plugin, "coin");
    }

    /** 铸造指定数量的金币物品（单叠上限 64，超出由调用方分叠处理）。 */
    public ItemStack mint(int amount) {
        ItemStack item = new ItemStack(material, Math.min(Math.max(amount, 1), material.getMaxStackSize()));
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName("§6" + displayName);
            meta.setCustomModelData(customModelData);
            meta.setLore(List.of("§7服务器货币，1 枚 = " + Money.format(
                    Money.coinsToCents(1, exchangeRate)) + " 金币余额"));
            meta.getPersistentDataContainer().set(coinKey, PersistentDataType.BYTE, (byte) 1);
            item.setItemMeta(meta);
        }
        return item;
    }

    /** 是否为真金币（PDC 标记判定）。 */
    public boolean isCoin(ItemStack item) {
        if (item == null || item.getType() != material || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null
                && meta.getPersistentDataContainer().has(coinKey, PersistentDataType.BYTE);
    }

    /** 背包内金币总枚数（主线程调用）。 */
    public int count(Inventory inv) {
        int total = 0;
        for (ItemStack item : inv.getStorageContents()) {
            if (isCoin(item)) {
                total += item.getAmount();
            }
        }
        return total;
    }

    /**
     * 从背包移除指定数量金币（主线程调用）。
     *
     * @return 实际移除数量（背包不足时返回已移除数；调用前应已用 {@link #count} 校验）
     */
    public int remove(Inventory inv, int amount) {
        int remaining = amount;
        for (ItemStack item : inv.getStorageContents()) {
            if (remaining <= 0) {
                break;
            }
            if (isCoin(item)) {
                int take = Math.min(remaining, item.getAmount());
                item.setAmount(item.getAmount() - take);
                if (item.getAmount() <= 0) {
                    inv.remove(item);
                }
                remaining -= take;
            }
        }
        return amount - remaining;
    }

    /**
     * 向背包放入金币（主线程调用，自动分叠）。
     *
     * @return 实际放入数量（空间不足时放入部分；调用前应预检空间）
     */
    public int add(Inventory inv, int amount) {
        int remaining = amount;
        // 先叠加到已有金币叠上
        for (ItemStack item : inv.getStorageContents()) {
            if (remaining <= 0) {
                break;
            }
            if (isCoin(item) && item.getAmount() < item.getMaxStackSize()) {
                int put = Math.min(remaining, item.getMaxStackSize() - item.getAmount());
                item.setAmount(item.getAmount() + put);
                remaining -= put;
            }
        }
        // 再放入新叠
        List<ItemStack> toAdd = new ArrayList<>();
        while (remaining > 0) {
            int put = Math.min(remaining, material.getMaxStackSize());
            toAdd.add(mint(put));
            remaining -= put;
        }
        for (ItemStack item : toAdd) {
            var left = inv.addItem(item);
            for (ItemStack leftover : left.values()) {
                remaining += leftover.getAmount();
            }
        }
        return amount - remaining;
    }

    /** 背包还能再放多少金币（主线程调用，用于 withdraw 预检）。 */
    public int spaceFor(Inventory inv) {
        int space = 0;
        for (ItemStack item : inv.getStorageContents()) {
            if (item == null || item.getType() == Material.AIR) {
                space += material.getMaxStackSize();
            } else if (isCoin(item)) {
                space += item.getMaxStackSize() - item.getAmount();
            }
        }
        return space;
    }
}
