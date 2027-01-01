package dev.mcagora.application;

import dev.mcagora.land.ChunkMath;

import java.util.Objects;
import java.util.UUID;

/** 跨世界坐标只认世界 UUID，不因同名复建或区块坐标重复而指向另一个世界。 */
public record WorldPoint(UUID world, int x, int y, int z) {
    public WorldPoint { Objects.requireNonNull(world); }

    public record Chunk(UUID world, int x, int z) {
        public Chunk { Objects.requireNonNull(world); }
    }

    public Chunk chunk() {
        return new Chunk(world, ChunkMath.chunkOf(x), ChunkMath.chunkOf(z));
    }

    /** M3 转存输入：替换旧落点，不重建领取历史。调用方还需在事务内复核受管身份和剩余量。 */
    public record Recovery(UUID receiptId, UUID owner, WorldPoint point, int remaining,
                           long freeUntil, long paidCents) {
        public Recovery {
            Objects.requireNonNull(receiptId);
            Objects.requireNonNull(owner);
            Objects.requireNonNull(point);
            if (remaining < 0 || paidCents < 0) throw new IllegalArgumentException("数量和已付费用不可为负");
        }

        public Recovery relocate(UUID retiringWorld, WorldPoint town) {
            if (!point.world.equals(retiringWorld) || town.world.equals(retiringWorld) || remaining == 0) {
                throw new IllegalStateException("待转存世界、目标或剩余量不符");
            }
            return new Recovery(receiptId, owner, town, remaining, freeUntil, paidCents);
        }
    }
}
