package dev.mcagora.economy;

import dev.mcagora.util.Money;

/**
 * §3.8/§8.2 定稿的交易税费公式（Phase 3 市场成交时调用；Phase 1 仅提供公式与单测）。
 * 基础税与公会抽成均以成交额全额为基数、独立计算：
 *   基础税   = round2(成交额 × 基础税率)
 *   公会抽成 = round2(成交额 × 卖家公会费率)
 *   卖家实得 = 成交额 − 基础税 − 公会抽成
 */
public final class TradeFeeMath {

    /** §8.5 基础交易税 5% = 50‰。 */
    public static final int BASE_TAX_PERMILLE = 50;

    public record Breakdown(long grossCents, long baseTaxCents, long guildFeeCents, long sellerNetCents) {}

    /** 默认基础税（5%）的兼容入口；市场成交应改用带 baseTaxPermille 的重载读取配置。 */
    public static Breakdown compute(long grossCents, int sellerGuildFeePermille) {
        return compute(grossCents, BASE_TAX_PERMILLE, sellerGuildFeePermille);
    }

    /** 基础税与公会抽成均以成交额全额为基数、独立计算（baseTaxPermille 来自 market.base-tax）。 */
    public static Breakdown compute(long grossCents, int baseTaxPermille,
                                    int sellerGuildFeePermille) {
        long base = Money.feeCents(grossCents, baseTaxPermille);
        long fee = Money.feeCents(grossCents, sellerGuildFeePermille);
        return new Breakdown(grossCents, base, fee, grossCents - base - fee);
    }

    private TradeFeeMath() {}
}
