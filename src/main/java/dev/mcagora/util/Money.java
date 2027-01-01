package dev.mcagora.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 货币工具：余额内部一律以"分"（long）存储，1 金币 = 100 分（§8.3）。
 * 所有费率类金额计算使用十进制定点运算并四舍五入到分（HALF_UP）。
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
        return BigDecimal.valueOf(amountCents).multiply(BigDecimal.valueOf(permille, 3))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /** 分 → "12.34" 显示字符串。 */
    public static String format(long cents) {
        return ofCents(cents).toPlainString();
    }

    /** 分 → BigDecimal（scale=2）。 */
    public static BigDecimal ofCents(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }

    /**
     * 解析玩家输入金额（"12"、"12.3"、"12.34"），返回分；精度超过 0.01（3 位及以上小数）或非法时抛异常。
     */
    public static long parseCents(String input) {
        if (input == null || !input.matches("-?[0-9]{1,17}(?:\\.[0-9]{1,2})?")) {
            throw new NumberFormatException("金额须精确到分");
        }
        try {
            return new BigDecimal(input).movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {
            throw new NumberFormatException("金额超出上限");
        }
    }

    /**
     * 解析抽成费率（0~0.05，步进 0.001），返回千分比整数（0~50）；非法抛异常。
     */
    public static int parsePermille(String input) {
        if (input == null || !input.matches("0(?:\\.[0-9]{1,3}0*)?")) {
            throw new NumberFormatException("费率须精确到千分位");
        }
        int p = new BigDecimal(input).movePointRight(3).intValueExact();
        if (p > 50) throw new NumberFormatException("费率不能超过 0.05");
        return p;
    }

    private Money() {}
}
