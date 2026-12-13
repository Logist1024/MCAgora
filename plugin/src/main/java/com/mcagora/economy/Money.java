package com.mcagora.economy;

/**
 * 货币工具（§8.3 精度定稿）：
 *
 * <ul>
 *   <li>最小货币单位 0.01 金币；内部一律以「分」（long）存储，1 金币 = 100 分；</li>
 *   <li>对外显示 2 位小数；金币物品为整数枚；</li>
 *   <li>税费/抽成四舍五入到分（§3.8）：全部整数运算，不使用浮点乘法，
 *       避免二进制浮点（如 0.002 无法精确表示）造成的 1 分级误差。</li>
 * </ul>
 */
public final class Money {

    /** 1 金币 = 100 分。 */
    public static final long CENTS_PER_GOLD = 100L;

    private Money() {
    }

    /** 分 → 显示字符串（2 位小数）。12345 → "123.45"；0 → "0.00"。 */
    public static String format(long cents) {
        long abs = Math.abs(cents);
        String sign = cents < 0 ? "-" : "";
        return sign + (abs / CENTS_PER_GOLD) + "." + String.format("%02d", abs % CENTS_PER_GOLD);
    }

    /**
     * 用户输入金额（金币字符串）→ 分。
     * 合法："100"、"100.5"、"100.50"；非法：负数、超过 2 位小数、非数字、空串。
     *
     * @return 分；非法输入返回 -1（调用方以消息提示，不落账）
     */
    public static long parseGold(String input) {
        if (input == null || input.isEmpty()) {
            return -1;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\d{1,15}(?:\\.(\\d{1,2}))?$").matcher(input);
        if (!m.matches()) {
            return -1;
        }
        String frac = m.group(1);
        long whole = Long.parseLong(input.split("\\.")[0]);
        long cents = whole * CENTS_PER_GOLD;
        if (frac != null) {
            if (frac.length() == 1) {
                cents += Long.parseLong(frac) * 10;
            } else {
                cents += Long.parseLong(frac);
            }
        }
        return cents;
    }

    /**
     * §3.8 税费公式核心：amount（分）× 费率 → 四舍五入到分。
     * 费率以千分分子表示（rateMilli：0.002 → 2，即 0.2%），范围 0~1000。
     * 整数实现：{@code (cents * rateMilli + 500) / 1000}，半分进位，无浮点误差。
     */
    public static long applyRateRound2(long cents, int rateMilli) {
        if (cents < 0 || rateMilli < 0) {
            throw new IllegalArgumentException("金额与费率不可为负: cents=" + cents + " rateMilli=" + rateMilli);
        }
        return (cents * rateMilli + 500) / 1000;
    }

    /** 千分分子费率 → 显示文本。2 → "0.2%"；5 → "0.5%"；0 → "0%"。 */
    public static String describeRate(int rateMilli) {
        int permille = rateMilli; // 千分位
        return String.format("%.1f%%", permille / 10.0).replaceAll("\\.0%", "%");
    }

    /** 金币物品枚数 → 分（1:1 兑换可配置：coins × 每枚金币数 × 100）。 */
    public static long coinsToCents(long coins, double goldPerCoin) {
        return Math.round(coins * goldPerCoin * CENTS_PER_GOLD);
    }

    /** 分 → 金币物品枚数（向下取整：不足 1 枚的部分不可提现）。 */
    public static long centsToCoins(long cents, double goldPerCoin) {
        if (goldPerCoin <= 0) {
            return 0;
        }
        return cents / Math.round(goldPerCoin * CENTS_PER_GOLD);
    }
}
