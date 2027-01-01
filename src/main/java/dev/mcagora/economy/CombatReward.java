package dev.mcagora.economy;

import java.util.SplittableRandom;
import java.util.UUID;

/** 同一只怪在配置不变时只对应一次抽取结果，不因事件重放再抽奖。 */
public final class CombatReward {
    private CombatReward() {}

    public static long cents(UUID mob, int chancePercent, int minCoins, int maxCoins) {
        if (chancePercent < 0 || chancePercent > 100 || minCoins < 0 || maxCoins < minCoins) {
            throw new IllegalArgumentException("击杀奖励配置超出范围");
        }
        var roll = new SplittableRandom(mob.getMostSignificantBits() ^ mob.getLeastSignificantBits());
        if (roll.nextInt(100) >= chancePercent) return 0;
        return Math.multiplyExact(roll.nextLong(minCoins, (long) maxCoins + 1), 100L);
    }
}
