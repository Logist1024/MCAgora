package dev.mcagora.web;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.shop.ShopCatalog;
import dev.mcagora.shop.ShopSellOps;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 网页背包适配层：**仅在主线程调用**（§11.6，HTTP 线程不得直接读 Bukkit 背包）。
 * 只负责把主背包快照化给网页展示（物品选择/卖出候选），不做业务写入。
 * 真正扣物/入账由 {@link dev.mcagora.shop.ShopSellOps} 与写队列完成。
 */
public final class WebInventoryBridge {

    private final McAgoraPlugin plugin;

    public WebInventoryBridge(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    /** 主背包物品行（slot 为主存储槽位 0..35；不含护甲/副手，与 /shop sell 口径一致）。 */
    public record SlotView(int slot, String material, String name, int amount,
                           boolean hasPdc, boolean sellable, long sellUnit, String version) {}

    /** 主背包快照。 */
    public List<SlotView> snapshot(Player player) {
        List<SlotView> out = new ArrayList<>();
        ItemStack[] storage = player.getInventory().getStorageContents();
        double rate = plugin.config().market().shopSellRate();
        for (int i = 0; i < storage.length; i++) {
            ItemStack item = storage[i];
            if (item == null || item.getType().isAir()) continue;
            Material mat = item.getType();
            ShopCatalog.Entry entry = plugin.shopCatalog().entry(mat);
            boolean hasPdc = ShopSellOps.hasMcAgoraPdc(item);
            boolean sellable = entry != null && entry.sellable() && !item.hasItemMeta();
            long sellUnit = sellable ? entry.sellCents(rate) : 0L;
            var selected = ShopSellOps.snapshot(plugin, i, item);
            if (selected == null) continue;
            String name = item.hasItemMeta() ? plugin.itemNames().ofStored(selected.name()) : plugin.itemNames().of(mat);
            out.add(new SlotView(i, mat.name(), name, item.getAmount(),
                    hasPdc, sellable, sellUnit, ShopSellOps.version(selected)));
        }
        return out;
    }
}
