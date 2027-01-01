package dev.mcagora;

import dev.mcagora.util.Money;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** §8.3/§8.2：最小货币单位 0.01，内部以"分"整数存储，税费四舍五入到分（HALF_UP）。 */
class MoneyTest {

    @Test
    void roundCentsHalfUp() {
        assertEquals(12345L, Money.roundCents(new BigDecimal("123.45")));
        assertEquals(1234L, Money.roundCents(new BigDecimal("12.34")));
        // 四舍五入到分：12.345 → 12.35、12.355 → 12.36
        assertEquals(1235L, Money.roundCents(new BigDecimal("12.345")));
        assertEquals(1236L, Money.roundCents(new BigDecimal("12.355")));
        assertEquals(0L, Money.roundCents(new BigDecimal("0.004")));
        assertEquals(1L, Money.roundCents(new BigDecimal("0.005")));
    }

    @Test
    void feeCentsRoundsToCent() {
        // 100.00 × 0.5% = 0.50 → 50 分
        assertEquals(50L, Money.feeCents(10000L, 5));
        // 100.00 × 5% = 5.00 → 500 分
        assertEquals(500L, Money.feeCents(10000L, 50));
        // 1.00 × 0.5% = 0.005 → HALF_UP → 0.01
        assertEquals(1L, Money.feeCents(100L, 5));
        // 0.01 × 0.5% = 0.00005 → 0 分（小额抽成按文档口径四舍五入到分）
        assertEquals(0L, Money.feeCents(1L, 5));
        // 0.40 × 0.2% = 0.0008 → 0 分
        assertEquals(0L, Money.feeCents(40L, 2));
        // 费率 0 → 0
        assertEquals(0L, Money.feeCents(99999L, 0));
        // 半分边界：0.10 × 5% = 0.005 → 0.01
        assertEquals(1L, Money.feeCents(10L, 50));
    }

    @Test
    void formatAndParse() {
        assertEquals("123.45", Money.format(12345L));
        assertEquals("0.05", Money.format(5L));
        assertEquals("0.00", Money.format(0L));
        assertEquals("-1.20", Money.format(-120L));
        assertEquals(12345L, Money.parseCents("123.45"));
        assertEquals(1200L, Money.parseCents("12"));
        assertEquals(1230L, Money.parseCents("12.3"));
        assertThrows(NumberFormatException.class, () -> Money.parseCents("12.345"));
        assertThrows(NumberFormatException.class, () -> Money.parseCents("abc"));
    }

    @Test
    void extremeValuesDoNotWrapOrPromoteInput() {
        assertEquals("-92233720368547758.08", Money.format(Long.MIN_VALUE));
        assertEquals(Long.MAX_VALUE, Money.parseCents(Money.format(Long.MAX_VALUE)));
        assertEquals(Long.MIN_VALUE, Money.parseCents(Money.format(Long.MIN_VALUE)));
        assertEquals(461_168_601_842_738_790L, Money.feeCents(Long.MAX_VALUE, 50));
        assertThrows(NumberFormatException.class, () -> Money.parseCents("92233720368547758.08"));
        assertThrows(NumberFormatException.class, () -> Money.parseCents("1e10"));
        assertThrows(NumberFormatException.class, () -> Money.parsePermille("1e-3"));
    }

    @Test
    void permilleRangeAndStep() {
        assertEquals(0, Money.parsePermille("0"));
        assertEquals(0, Money.parsePermille("0.000"));
        assertEquals(2, Money.parsePermille("0.002"));
        assertEquals(5, Money.parsePermille("0.005"));
        assertEquals(50, Money.parsePermille("0.05"));
        assertEquals(1, Money.parsePermille("0.001"));
        // 超上限 5%
        assertThrows(NumberFormatException.class, () -> Money.parsePermille("0.051"));
        // 步进细于 0.001
        assertThrows(NumberFormatException.class, () -> Money.parsePermille("0.0015"));
        assertThrows(NumberFormatException.class, () -> Money.parsePermille("-0.001"));
    }
}
