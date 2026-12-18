package dev.mcagora.economy;

import dev.mcagora.util.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 金币物品 ↔ 余额换算（1:1 可配置，§8.3）。 */
public final class CoinMath {

    /** n 枚金币价值多少分：round2(n × rate) × 100。 */
    public static long coinsToBalanceCents(long coins, BigDecimal rate) {
        return Money.roundCents(BigDecimal.valueOf(coins).multiply(rate));
    }

    /** 余额分最多能换多少枚金币（向下取整，提现须整数枚）。 */
    public static long balanceCentsToCoins(long cents, BigDecimal rate) {
        if (rate.signum() <= 0) return 0L;
        BigDecimal perCoinCents = rate.multiply(BigDecimal.valueOf(100));
        return BigDecimal.valueOf(cents).divide(perCoinCents, 0, RoundingMode.FLOOR).longValueExact();
    }

    private CoinMath() {}
}
