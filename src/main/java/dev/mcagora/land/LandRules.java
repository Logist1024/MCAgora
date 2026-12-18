package dev.mcagora.land;

import java.math.BigDecimal;

/**
 * 领地玩法参数（config.yml land 节 → 运行期规则；reload 后以新值生效）。
 * 默认值对照 §8.8；金额一律以"分"表示。
 */
public record LandRules(
        boolean worldEnabled,
        String worldName,
        long worldSeed,
        long normalRentCents,      // 2000 = 20.00/天
        long premiumRentCents,     // 6000 = 60.00/天
        int maxNormalPerGuild,     // 3
        int maxPremiumPerGuild,    // 1
        int maxPrepaidDays,        // 30
        int graceDays,             // 3
        boolean autoRenewDefault,  // true
        int warnMultiplierDays,    // 3（预警线 = 3 × 日租金总额）
        boolean opBypass) {

    public static LandRules defaults() {
        return new LandRules(true, "mcagora_land", 0L, 2000, 6000, 3, 1, 30, 3, true, 3, true);
    }

    /** 等级日租金（分）。 */
    public long rentCents(String tier) {
        return "PREMIUM".equals(tier) ? premiumRentCents : normalRentCents;
    }

    /** 金额工具：BigDecimal 元 → 分。 */
    public static long cents(BigDecimal amount) {
        return dev.mcagora.util.Money.roundCents(amount);
    }
}
