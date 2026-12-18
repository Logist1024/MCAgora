package dev.mcagora.land;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.InventoryHolder;

/**
 * 释放清容器（§5.5，决策 D-006）：主线程执行——加载地块覆盖的区块，
 * 清空所有容器（箱子/木桶/熔炉系列/漏斗/发射器/投掷器/潜影盒等 InventoryHolder
 * 方块与带背包实体如运输矿车）内的物品；建筑方块保留，容器方块本体保留。
 * 幂等：重复执行无副作用（宁丢勿刷，物品不可能复制）。
 */
public final class LandContainerClearer {

    private LandContainerClearer() {}

    /** @return 清空的容器数；世界不存在返回 -1。 */
    public static int clear(McAgoraPlugin plugin, int plotId) {
        World w = org.bukkit.Bukkit.getWorld(plugin.config().land().worldName());
        if (w == null) return -1;
        int x0 = GridMath.minX(plotId);
        int z0 = GridMath.minZ(plotId);
        int cleared = 0;
        for (int cx = x0 >> 4; cx <= (x0 + GridMath.PLOT_SIZE - 1) >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= (z0 + GridMath.PLOT_SIZE - 1) >> 4; cz++) {
                Chunk chunk = w.getChunkAt(cx, cz);
                for (BlockState state : chunk.getTileEntities()) {
                    if (state instanceof InventoryHolder holder) {
                        holder.getInventory().clear();
                        cleared++;
                    }
                }
                for (Entity entity : chunk.getEntities()) {
                    if (entity instanceof InventoryHolder holder) {
                        holder.getInventory().clear();
                        cleared++;
                    }
                }
            }
        }
        return cleared;
    }
}
