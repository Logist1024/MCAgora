package dev.mcagora.land;

/**
 * 区块数学（决策 D-039）：1 块地 = 1 个区块（16×16 方块），主世界任意未出租区块均可租，
 * 不再有固定网格边界。所有运算为纯整数、无 IO / 无 Bukkit，供高频事件路径使用。
 *
 * <p>稳定 64 位地块标识：{@code key = ((long)(cx + OFFSET) << 21) | (cz + OFFSET)}，
 * OFFSET = 1_000_000，cx / cz ∈ [-1_000_000, 1_000_000]，足以覆盖 MC 世界边界；
 * 越界抛 {@link IllegalArgumentException}。</p>
 */
public final class ChunkMath {

    /** 区块边长（方块）。 */
    public static final int CHUNK_SIZE = 16;

    /** 坐标编码偏移（支持负坐标）。 */
    public static final int OFFSET = 1_000_000;

    /** 允许的区块坐标范围（含端点）。 */
    public static final int MIN_CHUNK = -OFFSET;
    public static final int MAX_CHUNK = OFFSET;

    /** 低 21 位用于编码 cz + OFFSET（最大 2_000_000 < 2^21）。 */
    private static final int LOW_BITS = 21;
    private static final long LOW_MASK = (1L << LOW_BITS) - 1L;

    /** 方块坐标 → 区块坐标（向下取整，支持负数）。 */
    public static int chunkOf(int block) {
        return Math.floorDiv(block, CHUNK_SIZE);
    }

    /** 区块 X 的世界坐标下边界（含）。 */
    public static int minX(int cx) {
        return cx * CHUNK_SIZE;
    }

    /** 区块 Z 的世界坐标下边界（含）。 */
    public static int minZ(int cz) {
        return cz * CHUNK_SIZE;
    }

    /** 区块中心世界坐标 X。 */
    public static int centerX(int cx) {
        return cx * CHUNK_SIZE + CHUNK_SIZE / 2;
    }

    /** 区块中心世界坐标 Z。 */
    public static int centerZ(int cz) {
        return cz * CHUNK_SIZE + CHUNK_SIZE / 2;
    }

    /** 区块坐标是否可编码。 */
    public static boolean valid(int cx, int cz) {
        return cx >= MIN_CHUNK && cx <= MAX_CHUNK && cz >= MIN_CHUNK && cz <= MAX_CHUNK;
    }

    /** 区块坐标 → 稳定 64 位 key；越界抛 IllegalArgumentException。 */
    public static long keyOf(int cx, int cz) {
        if (!valid(cx, cz)) {
            throw new IllegalArgumentException("区块坐标越界: (" + cx + ", " + cz + ")");
        }
        return ((long) (cx + OFFSET) << LOW_BITS) | (cz + OFFSET);
    }

    /** key → 区块 X。 */
    public static int cxOf(long key) {
        return (int) ((key >>> LOW_BITS) - OFFSET);
    }

    /** key → 区块 Z。 */
    public static int czOf(long key) {
        return (int) ((key & LOW_MASK) - OFFSET);
    }

    /** 方块坐标所在的区块 key。 */
    public static long keyAt(int blockX, int blockZ) {
        return keyOf(chunkOf(blockX), chunkOf(blockZ));
    }

    private ChunkMath() {}
}
