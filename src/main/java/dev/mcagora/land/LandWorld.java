package dev.mcagora.land;

import org.bukkit.Location;
import org.bukkit.World;

/**
 * 领地所在世界（决策 D-039）：不再创建独立领地世界，领地就在主世界 {@code world} 里按区块租用。
 * 本类只提供区块中心地表传送点；世界引用由 {@code McAgoraPlugin.landWorld()} 懒取主世界。
 */
public final class LandWorld {

    /** 区块中心地表传送点（主线程调用；命令 / 传送入口）。 */
    public static Location tpPoint(World w, int cx, int cz) {
        int x = ChunkMath.centerX(cx);
        int z = ChunkMath.centerZ(cz);
        return new Location(w, x + 0.5, w.getHighestBlockAt(x, z).getY() + 1.0, z + 0.5);
    }

    private LandWorld() {}
}
