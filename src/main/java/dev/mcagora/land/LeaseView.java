package dev.mcagora.land;

/**
 * 租约内存快照（只读展示 / 高频保护判定用；权威校验一律在写队列事务内做）。
 * state ∈ ACTIVE / GRACE / RELEASING；day 字段为 ISO 日期键（见 DayKey）。
 * {@code plotKey} 为 64 位区块 key（见 {@link ChunkMath}），{@code cx/cz} 为区块坐标。
 */
public record LeaseView(
        long plotKey,
        int cx,
        int cz,
        int guildId,
        String tier,
        boolean autoRenew,
        String paidUntilDay,
        String graceUntilDay,
        String state,
        String lastSettledDay,
        long rentedAt) {

    public static final String ACTIVE = "ACTIVE";
    public static final String GRACE = "GRACE";
    public static final String RELEASING = "RELEASING";
    public static final String TIER_NORMAL = "NORMAL";
    public static final String TIER_PREMIUM = "PREMIUM";

    public boolean isNormal() {
        return TIER_NORMAL.equals(tier);
    }

    /** 地块日租金（分）。 */
    public long dailyRentCents(dev.mcagora.land.LandRules rules) {
        return rules.rentCents(tier);
    }
}
