package dev.mcagora.land;

import dev.mcagora.McAgoraPlugin;

/**
 * 释放流程装配（决策 D-006）：日结/对账/解散/管理命令共用的
 * "主线程清容器 → 队列事务删行（地块回自由池）" 两段式收尾。
 * 入口统一走主线程调度，杜绝队列线程触碰 Bukkit API（§P1 约束 2）。
 */
public final class LandReleaseFlow {

    private LandReleaseFlow() {}

    /** 主线程清容器 → completeRelease 删行；幂等，可安全重放（启动对账重入）。 */
    public static void clearAndComplete(McAgoraPlugin plugin, int plotId) {
        plugin.scheduler().sync(() -> {
            int cleared = LandContainerClearer.clear(plugin, plotId);
            plugin.land().completeRelease(plotId, System.currentTimeMillis())
                    .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                        if (t != null || r == null || !r.ok) {
                            plugin.getLogger().severe("[land] completeRelease plot=" + plotId
                                    + " failed: " + (t != null ? t : r == null ? "null" : r.code));
                            return;
                        }
                        plugin.getLogger().info("[land] plot " + plotId + " released, containers="
                                + cleared);
                    }));
        });
    }
}
