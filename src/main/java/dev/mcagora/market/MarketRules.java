package dev.mcagora.market;

/**
 * 市场/邮箱玩法参数（config.yml market 节；§4.3/§4.6/§8.5 默认值）。
 */
public record MarketRules(
        int baseTaxPermille,      // 50 = 基础交易税 5%（§8.5）
        int maxListingsPerPlayer, // 10
        long listingHours,        // 48
        int mailCapacity,         // 36
        double shopSellRate,      // 0.60（收购价 = 买价 × 60%）
        int gatherTarget,         // 每日任务目标（采集 64）
        int killTarget,           // 16
        int tradeTarget,          // 1（市场成交笔数，对手方去重）
        long rewardGatherCents,   // 3000
        long rewardKillCents,     // 4000
        long rewardTradeCents,    // 3000
        long bonusAllCents,       // 5000（全完成 +50）
        long checkinCents,        // 2000（连签第 7 天 = streak7Cents）
        long checkinStreakCents,  // 10000
        int checkinStreakDays,    // 7
        long onlineRewardCents,   // 1000（每 30 分钟）
        int onlineIntervalSeconds,// 1800
        long onlineDailyCapCents  // 8000
) {

    public static MarketRules defaults() {
        return new MarketRules(50, 10, 48, 36, 0.60, 64, 16, 1,
                3000, 4000, 3000, 5000, 2000, 10000, 7, 1000, 1800, 8000);
    }
}
