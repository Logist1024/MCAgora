package dev.mcagora.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 货币工具：余额内部一律以"分"（long）存储，1 金币 = 100 分（§8.3）。
 * 所有费率类金额计算使用整数运算并四舍五入到分（HALF_UP）。
 */
public final class Money {

    /** 金额（可为小数）→ 分，四舍五入到分（HALF_UP）。 */
    public static long roundCents(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
    }

    /** 按千分比费率计算费用：round2(amount × permille/1000)，HALF_UP。 */
    public static long feeCents(long amountCents, int permille) {
        if (permille <= 0) return 0L;
        if (amountCents <= 0) return 0L;
        return (amountCents * permille + 500L) / 1000L;
    }

    /** 分 → "12.34" 显示字符串。 */
    public static String format(long cents) {
        long abs = Math.abs(cents);
        long whole = abs / 100L;
        long frac = abs % 100L;
        return (cents < 0 ? "-" : "") + whole + "." + (frac < 10 ? "0" : "") + frac;
    }

    /** 分 → BigDecimal（scale=2）。 */
    public static BigDecimal ofCents(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }

    /**
     * 解析玩家输入金额（"12"、"12.3"、"12.34"），返回分；精度超过 0.01（3 位及以上小数）或非法时抛异常。
     */
    public static long parseCents(String input) {
        BigDecimal v = new BigDecimal(input);
        if (v.scale() > 2) {
            throw new NumberFormatException("precision beyond 0.01: " + input);
        }
        return v.movePointRight(2).longValueExact();
    }

    /**
     * 解析抽成费率（0~0.05，步进 0.001），返回千分比整数（0~50）；非法抛异常。
     */
    public static int parsePermille(String input) {
        BigDecimal v = new BigDecimal(input);
        BigDecimal permille = v.movePointRight(3);
        if (permille.stripTrailingZeros().scale() > 0) {
            throw new NumberFormatException("step finer than 0.001: " + input);
        }
        int p = permille.intValueExact();
        if (p < 0 || p > 50) {
            throw new NumberFormatException("out of range 0~0.05: " + input);
        }
        return p;
    }

    private Money() {}
}
