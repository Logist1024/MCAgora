package dev.mcagora;

import dev.mcagora.economy.CoinMath;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** §8.3 金币物品 ↔ 余额 1:1（可配置）换算边界。 */
class CoinMathTest {

    private static final BigDecimal ONE_TO_ONE = new BigDecimal("1.0");

    @Test
    void oneToOne() {
        assertEquals(100L, CoinMath.coinsToBalanceCents(1, ONE_TO_ONE));
        assertEquals(6400L, CoinMath.coinsToBalanceCents(64, ONE_TO_ONE));
        assertEquals(1, CoinMath.balanceCentsToCoins(100L, ONE_TO_ONE));
        assertEquals(0, CoinMath.balanceCentsToCoins(99L, ONE_TO_ONE));
        assertEquals(3, CoinMath.balanceCentsToCoins(350L, ONE_TO_ONE));
    }

    @Test
    void configurableRate() {
        BigDecimal rate = new BigDecimal("2"); // 1 枚 = 2.00
        assertEquals(200L, CoinMath.coinsToBalanceCents(1, rate));
        // 余额 300 分 = 3.00 → 1.5 枚 → 向下取整 1 枚
        assertEquals(1, CoinMath.balanceCentsToCoins(300L, rate));
    }

    @Test
    void zeroRateSafe() {
        assertEquals(0, CoinMath.balanceCentsToCoins(100L, BigDecimal.ZERO));
    }
}
