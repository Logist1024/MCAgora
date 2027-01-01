package dev.mcagora.shop;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.market.ItemCodec;
import dev.mcagora.shop.TradeService.*;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;

/** Bukkit 边界。所有快照和复核都在主线程，永不扫描其他槽凑数。 */
public final class ShopSellOps implements TradeService.Inventory {
    private final McAgoraPlugin plugin;

    public ShopSellOps(McAgoraPlugin plugin) { this.plugin = plugin; }

    public static boolean hasMcAgoraPdc(ItemStack item) {
        return item != null && item.hasItemMeta() && item.getItemMeta().getPersistentDataContainer()
                .getKeys().stream().anyMatch(key -> "mcagora".equals(key.getNamespace()));
    }

    public static Selection snapshot(McAgoraPlugin plugin, int slot, ItemStack item) {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("背包快照必须在主线程执行");
        if (item == null || item.getType().isAir() || item.getAmount() < 1) return null;
        return new Selection(slot, item.getAmount(), ItemCodec.encode(plugin, item), ItemCodec.nameOf(item));
    }

    /** 只用作旧快照比较，身份与可售判定仍以服务端为准。 */
    public static String version(Selection item) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(ByteBuffer.allocate(8).putInt(item.slot()).putInt(item.amount()).array());
            return HexFormat.of().formatHex(digest.digest(item.bytes()));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Override public CompletableFuture<Result<Void>> remove(Order order) {
        CompletableFuture<Result<Void>> result = new CompletableFuture<>();
        plugin.scheduler().sync(() -> {
            try {
                result.complete(removeNow(order));
            } catch (RuntimeException error) {
                result.completeExceptionally(error); // 包括写入后抛错：绝不能假设未扣物
            }
        });
        return result;
    }

    private Result<Void> removeNow(Order order) {
        Player p = Bukkit.getPlayer(order.owner());
        if (p == null || !p.isOnline()) return Result.fail("asset.offline");
        var action = order.kind() == Kind.SELL ? dev.mcagora.application.PlayerHub.Action.SHOP_SELL
                : dev.mcagora.application.PlayerHub.Action.MARKET_LIST;
        if (!p.hasPermission(action.permission())) return Result.fail("error.no-permission");
        var inv = p.getInventory();
        int slot = order.item().slot();
        if (order.requireHand() && inv.getHeldItemSlot() != slot) return Result.fail("asset.changed");
        ItemStack current = inv.getItem(slot);
        if (!order.item().matches(snapshot(plugin, slot, current))) return Result.fail("asset.changed");
        if (order.kind() == Kind.SELL) {
            var entry = plugin.shopCatalog().entry(current.getType());
            if (current.hasItemMeta() || entry == null || !entry.sellable()
                    || entry.sellCents(plugin.config().market().shopSellRate()) != order.unitCents()) {
                return Result.fail("asset.changed");
            }
        }
        int left = current.getAmount() - order.quantity();
        if (left < 0 || order.quantity() <= 0) return Result.fail("asset.changed");
        ItemStack remainder = current.clone();
        if (left > 0) remainder.setAmount(left);
        inv.setItem(slot, left == 0 ? null : remainder);
        ItemStack after = inv.getItem(slot);
        if (left == 0 ? after != null && !after.getType().isAir() : !remainder.equals(after)) {
            throw new IllegalStateException("扣物后槽位数量不符");
        }
        return Result.success(null);
    }
}
