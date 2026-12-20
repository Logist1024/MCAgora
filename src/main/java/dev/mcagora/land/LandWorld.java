package dev.mcagora.land;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;

import java.io.File;

/**
 * 领地世界（§5.2，决策 D-002）：启动时按配置创建（普通地形、种子可配），
 * 世界边界 2000×2000 与网格范围（-992~991）匹配；传送点取地块中心地表。
 */
public final class LandWorld {

    /** 边界边长（§8.8 默认 2000，网格 1984 居中留边）。 */
    public static final double BORDER_SIZE = 2000.0;

    /** 启动阶段调用：确保世界存在并设置边界。 */
    public static World ensure(McAgoraPlugin plugin) {
        String name = plugin.config().land().worldName();
        World w = Bukkit.getWorld(name);
        if (w == null) {
            // createWorld 对已存在的世界目录是"加载"而非"创建"，按目录是否存在区分日志措辞
            boolean firstTime = !new File(Bukkit.getWorldContainer(), name).exists();
            WorldCreator creator = new WorldCreator(name)
                    .environment(World.Environment.NORMAL)
                    .type(org.bukkit.WorldType.NORMAL)
                    .generateStructures(false);
            long seed = plugin.config().land().worldSeed();
            if (seed != 0) creator.seed(seed);
            w = creator.createWorld();
            plugin.getLogger().info("[land] 领地世界已" + (firstTime ? "创建" : "加载") + ": " + name
                    + " seed=" + (w != null ? w.getSeed() : "?"));
        }
        if (w != null) {
            w.getWorldBorder().setCenter(0.0, 0.0);
            w.getWorldBorder().setSize(BORDER_SIZE);
            w.setKeepSpawnInMemory(false);
        }
        return w;
    }

    /** 地块中心地表传送点（主线程调用；命令/传送入口）。 */
    public static Location tpPoint(World w, int plotId) {
        int x = GridMath.centerX(plotId);
        int z = GridMath.centerZ(plotId);
        return new Location(w, x + 0.5, w.getHighestBlockAt(x, z).getY() + 1.0, z + 0.5);
    }

    private LandWorld() {}
}
