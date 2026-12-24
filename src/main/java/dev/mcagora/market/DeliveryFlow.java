package dev.mcagora.market;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * 投递编排（发货统一模式，§4.6）：主线程把待投递记录发进背包；
 * 发不完/离线 → 邮箱（满则托管，同事务）。启动对账 + 购买/退还后即时泵送。
 * 宁丢勿刷方向：记录先从 pending_deliveries 删除，再发放；发放不完整回填邮箱。
 * 数量契约：item_bytes 是单件模板，row.quantity() 是件数；解码后强制 amount=1，
 * 兼容旧版本误把整组 amount 写进 bytes 的历史记录。
 */
public final class DeliveryFlow {

    private static final int BATCH = 32;

    private DeliveryFlow() {}

    /** 泵送一批；若批次满则继续泵送（递归节流到主线程 tick）。 */
    public static void pump(McAgoraPlugin plugin) {
        plugin.delivery().takeUndeliveredBatch(BATCH).whenComplete((rows, t) ->
                plugin.scheduler().sync(() -> {
                    if (t != null) {
                        plugin.getLogger().warning("[delivery] pump: " + t);
                        return;
                    }
                    for (DeliveryService.ItemRow row : rows) {
                        deliverOne(plugin, row);
                    }
                    if (rows.size() >= BATCH) {
                        pump(plugin); // 还有积压，继续
                    }
                }));
    }

    /** 单条投递：主线程发放；剩余进邮箱/托管。 */
    private static void deliverOne(McAgoraPlugin plugin, DeliveryService.ItemRow row) {
        ItemStack item = ItemCodec.decode(plugin, row.itemBytes());
        if (item == null) {
            // 序列化损坏：占位记录进邮箱等待管理员处理，不静默丢弃
            plugin.getLogger().severe("[delivery] 不可解析物品记录 #" + row.id()
                    + " owner=" + row.owner() + " name=" + row.itemName());
            plugin.delivery().overflow(row.owner(), row.itemBytes(), row.itemName(),
                    row.quantity(), row.reason() + "/CORRUPT", System.currentTimeMillis());
            return;
        }
        item.setAmount(1);
        int total = row.quantity();
        int given = 0;
        Player p = Bukkit.getPlayer(row.owner());
        boolean online = p != null && p.isOnline();
        if (online) {
            for (int i = 0; i < total; i++) {
                var leftover = p.getInventory().addItem(item.clone());
                if (leftover.isEmpty()) {
                    given++;
                } else {
                    break; // 背包满
                }
            }
        }
        int remaining = total - given;
        if (remaining > 0) {
            long now = System.currentTimeMillis();
            String reason = online ? row.reason() + "/INVENTORY_FULL" : row.reason() + "/OFFLINE";
            plugin.delivery().overflow(row.owner(), row.itemBytes(), row.itemName(),
                    remaining, reason, now);
            if (online) {
                plugin.messages().send(p, "mail.overflow-notice", remaining,
                        ItemCodec.ItemName.of(item));
            }
        }
    }

    /** 启动对账：清空积压（§任务书：启动时对账未投递记录）。 */
    public static void reconcileOnBoot(McAgoraPlugin plugin) {
        pump(plugin);
    }

    /** 邮箱领取：先删记录（tx）→ 主线程发放 → 溢出回邮箱。返回是否可领取。 */
    public static void claim(McAgoraPlugin plugin, Player player,
                             DeliveryService.ItemRow row) {
        ItemStack item = ItemCodec.decode(plugin, row.itemBytes());
        if (item == null) {
            plugin.getLogger().severe("[mail] 不可解析邮箱物品 #" + row.id());
            return;
        }
        item.setAmount(1);
        int given = 0;
        for (int i = 0; i < row.quantity(); i++) {
            if (player.getInventory().addItem(item.clone()).isEmpty()) {
                given++;
            } else {
                break;
            }
        }
        int remaining = row.quantity() - given;
        if (remaining > 0) {
            plugin.delivery().overflow(player.getUniqueId(), row.itemBytes(), row.itemName(),
                    remaining, row.reason() + "/INVENTORY_FULL", System.currentTimeMillis());
            plugin.messages().send(player, "mail.claim-partial", given, remaining);
        } else {
            plugin.messages().send(player, "mail.claim-ok", ItemCodec.ItemName.of(item),
                    row.quantity());
        }
    }
}
