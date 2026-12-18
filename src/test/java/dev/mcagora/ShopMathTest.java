package dev.mcagora;

import dev.mcagora.shop.ShopMath;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** §8.4：60% 价差与舍入（HALF_UP 到 0.01）。 */
class ShopMathTest {

    @Test
    void sellPriceIsSixtyPercentHalfUp() {
        // §8.4 示例复核：面包 5.00→3.00、铁锭 20.00→12.00、钻石 200.00→120.00
        assertEquals(300, ShopMath.sellCents(500, 0.60));
        assertEquals(1200, ShopMath.sellCents(2000, 0.60));
        assertEquals(12000, ShopMath.sellCents(20000, 0.60));
        // 舍入：2.00 × 0.6 = 1.20；1.50 × 0.6 = 0.90；1.00×0.6=0.60；0.50×0.6=0.30
        assertEquals(120, ShopMath.sellCents(200, 0.60));
        assertEquals(90, ShopMath.sellCents(150, 0.60));
        assertEquals(60, ShopMath.sellCents(100, 0.60));
        assertEquals(30, ShopMath.sellCents(50, 0.60));
        // HALF_UP：2.50×0.6=1.50；3.00×0.6=1.80；0.25×0.6=0.15
        assertEquals(150, ShopMath.sellCents(250, 0.60));
        assertEquals(180, ShopMath.sellCents(300, 0.60));
        assertEquals(15, ShopMath.sellCents(25, 0.60));
        // 0.605 角界：1.75×0.6=1.05
        assertEquals(105, ShopMath.sellCents(175, 0.60));
        // 浮点边界：0.6×(4.05)=2.43
        assertEquals(243, ShopMath.sellCents(405, 0.60));
    }

    @Test
    void customRateApplies() {
        assertEquals(500, ShopMath.sellCents(1000, 0.50));
        assertEquals(700, ShopMath.sellCents(1000, 0.70));
        assertEquals(0, ShopMath.sellCents(0, 0.60));
    }
}
