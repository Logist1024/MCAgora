package dev.mcagora.shop;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 系统商店价差数学（§4.2/§8.4）：收购价 = 出售价 × 60%（可配置），四舍五入到 0.01。
 * 纯函数，无 Bukkit 依赖。
 */
public final class ShopMath {

    /** 收购价（分）= buy × rate，HALF_UP 到分。 */
    public static long sellCents(long buyCents, double rate) {
        if (buyCents <= 0) return 0;
        return BigDecimal.valueOf(buyCents)
                .multiply(BigDecimal.valueOf(rate))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    /** 整单金额：单价 × 数量。 */
    public static long totalCents(long unitCents, int quantity) {
        return Math.multiplyExact(unitCents, quantity);
    }

    private ShopMath() {}
}
