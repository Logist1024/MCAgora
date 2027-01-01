package dev.mcagora.market;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.application.PlayerHub;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Bukkit 适配：命令、GUI 和 Web 共用领取编排，绝不在写队列中操作玩家背包。 */
public final class DeliveryFlow {
    private static final int BATCH = 32;

    private DeliveryFlow() {}

    private static Executor main(McAgoraPlugin plugin) {
        return task -> {
            if (!plugin.isEnabled()) throw new IllegalStateException("插件正在关闭");
            plugin.scheduler().sync(task);
        };
    }

    private static DeliveryService.Inventory inventory(McAgoraPlugin plugin) {
        return row -> {
            if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("投递不在主线程");
            Player player = Bukkit.getPlayer(row.owner());
            if (player == null || !player.isOnline()) return () -> false;
            ItemStack item = ItemCodec.decode(plugin, row.itemBytes());
            if (item == null || item.getType().isAir()) throw new IllegalStateException("无效物品");
            item.setAmount(1);
            return () -> player.isOnline() && player.getInventory().addItem(item.clone()).isEmpty();
        };
    }

    public static void pump(McAgoraPlugin plugin) {
        // 只在主线程读写，避免在玩家可见的凭证中携带 UUID 或原物品数据。
        var owners = new java.util.HashMap<Long, UUID>();
        var bag = inventory(plugin);
        plugin.delivery().pump(BATCH, main(plugin), row -> {
            owners.put(row.id(), row.owner());
            return bag.prepare(row);
        }).whenComplete((result, error) -> {
            if (error != null || !result.ok) {
                plugin.getLogger().severe("[delivery] 投递批次失败，请核对投递凭证");
                return;
            }
            if (result.value.isEmpty()) return;
            plugin.scheduler().sync(() -> {
                for (var receipt : result.value) {
                    UUID owner = owners.get(receipt.sourceId());
                    Player player = owner == null ? null : Bukkit.getPlayer(owner);
                    if (receipt.state().equals("REVIEW")) {
                        plugin.getLogger().warning("[delivery] 待核对：" + receipt.operationId());
                        if (player != null && player.isOnline()) {
                            plugin.messages().send(player, "mail.review", receipt.operationId());
                        }
                    } else if (receipt.remaining() > 0 && player != null && player.isOnline()) {
                        plugin.messages().send(player, "mail.receipt", receipt.operationId(), receipt.given(),
                                receipt.remaining(), receipt.state().equals("MAILED") ? "已转邮箱" : "已转托管");
                    }
                }
                if (result.value.size() == BATCH) pump(plugin);
            });
        });
    }

    public static void reconcileOnBoot(McAgoraPlugin plugin) { pump(plugin); }

    public static CompletableFuture<Result<List<DeliveryService.Receipt>>> claim(
            McAgoraPlugin plugin, UUID owner, Long mailId, UUID requestId, long now) {
        var response = new CompletableFuture<Result<List<DeliveryService.Receipt>>>();
        Runnable authorize = () -> {
            try {
                Player player = Bukkit.getPlayer(owner);
                var auth = PlayerHub.authorize(PlayerHub.Action.MAIL_CLAIM, owner, owner,
                        player != null && player.isOnline(), node -> player != null && player.hasPermission(node));
                if (!auth.ok) {
                    response.complete(Result.fail(auth.code, auth.args));
                    return;
                }
                plugin.delivery().claim(owner, mailId, requestId, now, main(plugin), inventory(plugin))
                        .whenComplete((result, error) -> {
                            response.complete(error == null ? result : Result.fail("error.internal"));
                            if (error != null || !result.ok) return;
                            if (result.value.stream().anyMatch(r -> r.state().equals("REVIEW"))) {
                                plugin.getLogger().warning("[delivery] 领取待核对：" + requestId);
                            }
                            plugin.delivery().escrowSweep(System.currentTimeMillis());
                        });
            } catch (RuntimeException e) {
                response.complete(Result.fail("error.internal"));
            }
        };
        if (Bukkit.isPrimaryThread()) authorize.run(); else main(plugin).execute(authorize);
        return response;
    }
}
