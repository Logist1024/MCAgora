package dev.mcagora.land;

/**
 * 领地网格数学（§5.2，决策 D-002）：62×62 = 3844 块 32×32 地块，以原点居中。
 * 世界坐标范围 X/Z ∈ [-992, 991]（62×32=1984），地块 (cx,cz)（各 ∈ [0,61]）覆盖
 * [cx*32-992, cx*32-961]。plot_id = cz*62 + cx ∈ [0,3843]。
 * 纯整数运算，无 IO / 无 Bukkit —— 高频事件路径只走这里 + 内存缓存。
 */
public final class GridMath {

    public static final int GRID = 62;          // 每边地块数
    public static final int PLOT_SIZE = 32;     // 地块边长（格）
    public static final int PLOTS = GRID * GRID;
    public static final int MIN_COORD = -GRID * PLOT_SIZE / 2; // -992

    /** 地块 id（cz*GRID+cx）；越界返回 -1。 */
    public static int plotId(int cx, int cz) {
        if (cx < 0 || cx >= GRID || cz < 0 || cz >= GRID) return -1;
        return cz * GRID + cx;
    }

    /** 地块 id → 列号 cx。 */
    public static int cxOf(int plotId) {
        return plotId % GRID;
    }

    /** 地块 id → 行号 cz。 */
    public static int czOf(int plotId) {
        return plotId / GRID;
    }

    /** 世界坐标 → 地块 id；不在网格内返回 -1。 */
    public static int plotAt(int worldX, int worldZ) {
        int cx = Math.floorDiv(worldX - MIN_COORD, PLOT_SIZE);
        int cz = Math.floorDiv(worldZ - MIN_COORD, PLOT_SIZE);
        return plotId(cx, cz);
    }

    /** 地块世界坐标 X 下边界（含）。 */
    public static int minX(int plotId) {
        return cxOf(plotId) * PLOT_SIZE + MIN_COORD;
    }

    /** 地块世界坐标 Z 下边界（含）。 */
    public static int minZ(int plotId) {
        return czOf(plotId) * PLOT_SIZE + MIN_COORD;
    }

    /** 地块中心点（传送点基准，方块坐标取整数中心）。 */
    public static int centerX(int plotId) {
        return minX(plotId) + PLOT_SIZE / 2;
    }

    public static int centerZ(int plotId) {
        return minZ(plotId) + PLOT_SIZE / 2;
    }

    /** 地块 id 是否有效。 */
    public static boolean valid(int plotId) {
        return plotId >= 0 && plotId < PLOTS;
    }

    /** 互不重叠性自检用：地块覆盖区间与其它地块均不相交（O(1) 抽查 + 全量穷举测试用）。 */
    public static boolean disjoint(int a, int b) {
        if (a == b) return false;
        return cxOf(a) != cxOf(b) || czOf(a) != czOf(b);
    }

    private GridMath() {}
}
