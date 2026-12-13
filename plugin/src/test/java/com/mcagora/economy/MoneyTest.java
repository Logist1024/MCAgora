package com.mcagora.economy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Money 精度测试（§3.8 / §8.2 / §8.3 DoD：1:1 兑换与 0.01 精度正确）。
 */
class MoneyTest {

    @Test
    void formatCentPrecision() {
        assertEquals("0.00", Money.format(0));
        assertEquals("0.01", Money.format(1));
        assertEquals("1.00", Money.format(100));
        assertEquals("123.45", Money.format(12345));
        assertEquals("99.99", Money.format(9999));
        assertEquals("0.05", Money.format(5));
    }

    @Test
    void parseGoldAccepts() {
        assertEquals(10000, Money.parseGold("100"));
        assertEquals(10050, Money.parseGold("100.5"));
        assertEquals(10050, Money.parseGold("100.50"));
        assertEquals(1, Money.parseGold("0.01"));
        assertEquals(0, Money.parseGold("0"));
        assertEquals(5, Money.parseGold("0.05"));
        assertEquals(12345678, Money.parseGold("123456.78"));
    }

    @Test
    void parseGoldRejects() {
        // 超过 2 位小数 / 负数 / 非数字 / 空 / 前导符号
        assertEquals(-1, Money.parseGold("100.505"));
        assertEquals(-1, Money.parseGold("-1"));
        assertEquals(-1, Money.parseGold("abc"));
        assertEquals(-1, Money.parseGold(""));
        assertEquals(-1, Money.parseGold(null));
        assertEquals(-1, Money.parseGold("1,000"));
        assertEquals(-1, Money.parseGold("+100"));
        assertEquals(-1, Money.parseGold("100."));
    }

    /**
     * §3.8 文档对账用例：成交 100.00、卖家为成员（0.5%）：
     * 基础税 5.00、抽成 0.50、实得 94.50。
     */
    @Test
    void taxFormulaDocExample() {
        long priceCents = 10000;               // 100.00
        long baseTax = Money.applyRateRound2(priceCents, 50);   // 5%
        long commission = Money.applyRateRound2(priceCents, 5); // 0.5%
        long sellerNet = priceCents - baseTax - commission;
        assertEquals(500, baseTax, "基础税 5.00");
        assertEquals(50, commission, "抽成 0.50");
        assertEquals(9450, sellerNet, "卖家实得 94.50");
    }

    /** 四舍五入到分：0.5 分进位、<0.5 分舍去。 */
    @Test
    void roundHalfUpToCent() {
        assertEquals(1, Money.applyRateRound2(10, 50), "0.5 分 → 进位 1");
        assertEquals(0, Money.applyRateRound2(9, 50), "0.45 分 → 舍去 0");
        assertEquals(0, Money.applyRateRound2(1, 50), "0.05 分 → 舍去 0");
        assertEquals(3, Money.applyRateRound2(500, 5), "2.5 分 → 进位 3");
        assertEquals(2, Money.applyRateRound2(499, 5), "2.495 分 → 2");
    }

    /** 小额抽成不为零闭环（§0 P1-1 修复验证）：0.01 金币交易费率 0.5% → 0 分（0.005 分）；1.00 × 0.2% → 0.2 分 → 0 分；3.00 × 0.5% → 1.5 分 → 2 分。 */
    @Test
    void smallAmountCommission() {
        assertEquals(0, Money.applyRateRound2(1, 5));     // 0.01 金币 × 0.5% = 0.005 分 → 0
        assertEquals(0, Money.applyRateRound2(100, 2));   // 1.00 金币 × 0.2% = 0.2 分 → 0
        assertEquals(2, Money.applyRateRound2(300, 5));   // 3.00 金币 × 0.5% = 1.5 分 → 2（进位）
    }

    @Test
    void describeRate() {
        assertEquals("0.2%", Money.describeRate(2));
        assertEquals("0.5%", Money.describeRate(5));
        assertEquals("0%", Money.describeRate(0));
        assertEquals("5%", Money.describeRate(50));
    }

    @Test
    void coinExchange() {
        assertEquals(100, Money.coinsToCents(1, 1.0));    // 1 枚 = 1.00
        assertEquals(10000, Money.coinsToCents(100, 1.0));
        assertEquals(50, Money.coinsToCents(1, 0.5));     // 可配置比 0.5 金/枚 → 50 分
        assertEquals(1, Money.centsToCoins(150, 1.0));    // 1.50 金 → 1 枚（向下取整）
        assertEquals(3, Money.centsToCoins(350, 1.0));
        assertEquals(1, Money.centsToCoins(199, 1.0));
    }
}
