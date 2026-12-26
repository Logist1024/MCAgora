package dev.mcagora;

import dev.mcagora.config.ConfigGuard;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.6.1 / D-049 配置护栏纯函数测试。 */
class ConfigGuardTest {

    @Test
    void baseTaxIsClampedToUnitInterval() {
        List<String> w = new ArrayList<>();
        assertEquals(50, ConfigGuard.baseTaxPermille("0.05", w));
        assertEquals(0, ConfigGuard.baseTaxPermille("0", w));
        assertEquals(999, ConfigGuard.baseTaxPermille("0.999", w));
        assertTrue(w.isEmpty(), "合法值不应产生告警");

        List<String> w2 = new ArrayList<>();
        assertEquals(50, ConfigGuard.baseTaxPermille("5", w2), "写成 5（500%）应回退 5%");
        assertEquals(50, ConfigGuard.baseTaxPermille("-0.1", w2));
        assertEquals(50, ConfigGuard.baseTaxPermille("abc", w2));
        assertEquals(3, w2.size());
    }

    @Test
    void positiveCentsFallsBackWhenNonPositive() {
        List<String> w = new ArrayList<>();
        assertEquals(500, ConfigGuard.positiveCents("5.00", 500, "land.rent.normal-per-day", w));
        assertTrue(w.isEmpty());
        assertEquals(500, ConfigGuard.positiveCents("0", 500, "land.rent.normal-per-day", w));
        assertEquals(1500, ConfigGuard.positiveCents("-1", 1500, "land.rent.premium-per-day", w));
        assertEquals(500, ConfigGuard.positiveCents("abc", 500, "land.rent.normal-per-day", w));
        assertEquals(3, w.size());
    }

    @Test
    void atLeastIntUsesFallback() {
        List<String> w = new ArrayList<>();
        assertEquals(30, ConfigGuard.atLeastInt(0, 1, 30, "daily.online-interval-minutes", w));
        assertEquals(7, ConfigGuard.atLeastInt(-3, 1, 7, "daily.checkin-streak-days", w));
        assertEquals(5, ConfigGuard.atLeastInt(5, 1, 7, "x", w));
        assertEquals(2, w.size());
    }

    @Test
    void moduleModeRejectsBogus() {
        List<String> w = new ArrayList<>();
        assertEquals("readonly", ConfigGuard.moduleMode("READONLY", "guild", w));
        assertEquals("off", ConfigGuard.moduleMode("off", "guild", w));
        assertEquals("readwrite", ConfigGuard.moduleMode("bogus", "guild", w));
        assertEquals(1, w.size());
    }
}
