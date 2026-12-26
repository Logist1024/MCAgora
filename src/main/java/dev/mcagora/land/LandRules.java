package dev.mcagora.land;

import java.math.BigDecimal;

/**
 * 领地玩法参数（config.yml land 节 → 运行期规则；reload 后以新值生效，决策 D-039~D-042）。
 * 默认值：主世界按区块租地、出生点双圈（16 保护 / 128 禁租）、普通 5.00/天、高级 15.00/天、
 * 每公会数量不限（0 = 不限）。金额一律以"分"表示。
 *
 * <p>{@code spawnX}/{@code spawnZ} 为世界出生点方块坐标（由 PluginConfig 从主世界读取；
 * 测试默认 0,0），用于禁租圈判定。</p>
 */
public record LandRules(
        String worldName,          // "world"（仅主世界）
        int spawnX,                // 世界出生点 X
        int spawnZ,                // 世界出生点 Z
        int spawnProtectRadius,    // 出生点禁止破坏/放置半径（OP 可绕过）
        int spawnRentRadius,       // 出生点禁止租地半径
        long normalRentCents,      // 500 = 5.00/天/区块
        long premiumRentCents,     // 1500 = 15.00/天/区块
        int maxNormalPerGuild,     // 0 = 不限
        int maxPremiumPerGuild,    // 0 = 不限
        int maxPrepaidDays,        // 30
        int graceDays,             // 3
        boolean autoRenewDefault,  // true
        int warnMultiplierDays,    // 3（预警线 = 3 × 日租金总额）
        boolean opBypass) {

    public static LandRules defaults() {
        return new LandRules("world", 0, 0, 16, 128, 500, 1500, 0, 0, 30, 3, true, 3, true);
    }

    /** 等级日租金（分）。 */
    public long rentCents(String tier) {
        return "PREMIUM".equals(tier) ? premiumRentCents : normalRentCents;
    }

    /** 是否落在出生点保护圈内（水平距离 &lt; spawnProtectRadius；纯函数，便于单测）。 */
    public boolean inSpawnProtect(double x, double z) {
        if (spawnProtectRadius <= 0) return false;
        double dx = x - (spawnX + 0.5);
        double dz = z - (spawnZ + 0.5);
        return Math.sqrt(dx * dx + dz * dz) < spawnProtectRadius;
    }

    /** 金额工具：BigDecimal 元 → 分。 */
    public static long cents(BigDecimal amount) {
        return dev.mcagora.util.Money.roundCents(amount);
    }
}
