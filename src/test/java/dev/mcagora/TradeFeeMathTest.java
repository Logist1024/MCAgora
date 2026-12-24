package dev.mcagora;

import dev.mcagora.economy.TradeFeeMath;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** §3.8/§8.2 税费公式对账用例：基础税与公会抽成均以成交额全额为基数、独立计算。 */
class TradeFeeMathTest {

    @Test
    void specExample() {
        // 文档示例：成交 100.00、成员 0.5% → 基础税 5.00、抽成 0.50、实得 94.50
        var b = TradeFeeMath.compute(10000L, 5);
        assertEquals(500L, b.baseTaxCents());
        assertEquals(50L, b.guildFeeCents());
        assertEquals(9450L, b.sellerNetCents());
    }

    @Test
    void smallAmounts() {
        // 0.01 成交：基础税 0.0005→0，抽成(0.5%) 0.00005→0，实得 0.01
        var b = TradeFeeMath.compute(1L, 5);
        assertEquals(0L, b.baseTaxCents());
        assertEquals(0L, b.guildFeeCents());
        assertEquals(1L, b.sellerNetCents());
    }

    @Test
    void maxCombinedTax() {
        // 基础 5% + 上限 5% = 合计最高 10%：100.00 → 5.00 + 5.00 → 90.00
        var b = TradeFeeMath.compute(10000L, 50);
        assertEquals(500L, b.baseTaxCents());
        assertEquals(500L, b.guildFeeCents());
        assertEquals(9000L, b.sellerNetCents());
    }

    @Test
    void zeroFee() {
        // 会长免收（0）→ 仅基础税
        var b = TradeFeeMath.compute(10000L, 0);
        assertEquals(500L, b.baseTaxCents());
        assertEquals(0L, b.guildFeeCents());
        assertEquals(9500L, b.sellerNetCents());
    }

    @Test
    void configurableBaseTaxIsUsedByOverload() {
        // 2026-12-24：market.base-tax 此前被读取但未使用；重载允许传入配置值（如 3%）。
        var b = TradeFeeMath.compute(10000L, 30, 5);
        assertEquals(300L, b.baseTaxCents());
        assertEquals(50L, b.guildFeeCents());
        assertEquals(9650L, b.sellerNetCents());
    }
}
