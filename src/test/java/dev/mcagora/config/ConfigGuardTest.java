package dev.mcagora.config;

import dev.mcagora.market.MarketRules;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConfigGuardTest {
    @TempDir Path root;
    final List<String> warnings = new ArrayList<>();
    final YamlConfiguration yaml = new YamlConfiguration();

    @BeforeEach void defaults() throws Exception {
        yaml.load(Path.of("src/main/resources/config.yml").toFile());
    }

    PluginConfig parse() { return PluginConfig.parse(yaml, root, 1, -2, warnings); }

    @Test void catalogsRejectSilentRoundingAndInvalidStockInsteadOfSellingUnlimited() throws Exception {
        var shop = new YamlConfiguration();
        shop.load(Path.of("src/main/resources/shop.yml").toFile());
        assertFalse(new dev.mcagora.shop.ShopCatalog(shop).all().isEmpty());
        for (String field : List.of("buy: 1.005", "buy: 1, sell: 1.01", "buy: 1, sell: -1")) {
            shop.loadFromString("categories:\n  食物:\n    - {material: BREAD, " + field + "}\n");
            var ex = assertThrows(IllegalStateException.class, () -> new dev.mcagora.shop.ShopCatalog(shop));
            assertTrue(ex.getMessage().contains("categories.食物[0]." + (field.contains("sell") ? "sell" : "buy")));
        }
        var special = new YamlConfiguration();
        special.load(Path.of("src/main/resources/special-items.yml").toFile());
        assertFalse(new dev.mcagora.special.SpecialCatalog(special).isEmpty());
        for (Object invalid : List.of(-1, "错误", 2.5, Long.MAX_VALUE)) {
            special.set("items.golden-crown.limited", invalid);
            var ex = assertThrows(IllegalStateException.class, () -> new dev.mcagora.special.SpecialCatalog(special));
            assertTrue(ex.getMessage().contains("golden-crown.limited"));
        }
    }

    @Test void defaultsAreValid() {
        var config = parse();
        assertEquals(MarketRules.defaults(), config.market());
        assertEquals("readwrite", config.web().modules().get("guild"));
        assertEquals(-2, config.land().spawnZ());
        assertEquals(root.resolve("mcagora.db"), config.dbFile());
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test void baseTaxIsClampedToUnitInterval() {
        for (int permille : List.of(0, 50, 999)) {
            yaml.set("market.base-tax", permille / 1000d);
            assertEquals(permille, parse().market().baseTaxPermille());
        }
        assertTrue(warnings.isEmpty());
        for (String invalid : List.of("5", "-0.1", "abc", "0.9999")) {
            yaml.set("market.base-tax", invalid);
            assertEquals(50, parse().market().baseTaxPermille());
        }
        assertEquals(4, warnings.size());
    }

    @Test void positiveCentsFallsBackWhenNonPositive() {
        yaml.set("land.rent.normal-per-day", "0");
        yaml.set("land.rent.premium-per-day", "-1");
        yaml.set("daily.online-reward", 0);
        yaml.set("tasks.reward-kill", "abc");
        yaml.set("tasks.reward-gather", "3.456");
        var config = parse();
        assertEquals(500, config.land().normalRentCents());
        assertEquals(1500, config.land().premiumRentCents());
        assertEquals(MarketRules.defaults(), config.market());
        assertEquals(5, warnings.size());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("daily.online-reward") && w.contains("10.00")));
    }

    @Test void integerRangeAndTimesUseExplicitFallbacks() {
        yaml.set("daily.online-interval-minutes", Integer.MAX_VALUE);
        yaml.set("daily.checkin-streak-days", -3);
        yaml.set("tasks.gather-target", 0);
        yaml.set("tasks.kill-target", 5);
        yaml.set("timezone", "invalid");
        yaml.set("backup.time", "99:99");
        yaml.set("drops.normal-min", 9);
        yaml.set("drops.normal-max", -1);
        yaml.set("drops.chance-percent", 101);
        var config = parse();
        assertEquals(1800, config.market().onlineIntervalSeconds());
        assertEquals(7, config.market().checkinStreakDays());
        assertEquals(64, config.market().gatherTarget());
        assertEquals(5, config.market().killTarget());
        assertEquals(ZoneId.of("Asia/Shanghai"), config.timezone());
        assertEquals(LocalTime.of(4, 0), config.backupTime());
        assertEquals(9, config.dropsNormalMax());
        assertEquals(50, config.dropsChancePercent());
        assertEquals(7, warnings.size());
        assertTrue(warnings.stream().allMatch(w -> w.contains("已回退")));
    }

    @Test void moduleModeFailsClosedAndWebConfigDoesNotLogSecrets() {
        yaml.set("web.modules.guild", "READONLY");
        yaml.set("web.modules.land", "off");
        yaml.set("web.modules.shopmarket", "bogus");
        yaml.set("web.modules.overview", null);
        yaml.set("web.tls.password", "private-value");
        var config = parse();
        assertEquals("readonly", config.web().modules().get("guild"));
        for (String module : List.of("land", "shopmarket", "overview")) {
            assertEquals("off", config.web().modules().get(module));
        }
        assertFalse(config.toString().contains("private-value"));
        assertEquals(1, warnings.size());
    }

    @Test void distinctProfilesAndNoSilentSwitchOnReload() {
        assertEquals(root, RuntimeFiles.directory(root, "production"));
        for (String profile : List.of("test", "development")) {
            var dir = RuntimeFiles.directory(root, profile);
            assertEquals(root.resolve("profiles/" + profile + "/mcagora.db"), RuntimeFiles.database(dir, "mcagora.db"));
        }
        assertThrows(IllegalStateException.class, () -> RuntimeFiles.directory(root, "typo"));
        var config = parse();
        yaml.set("web.modules.shopmarket", "readonly");
        config.requireReloadable(parse());
        yaml.set("web.port", 8787);
        assertThrows(IllegalStateException.class, () -> config.requireReloadable(parse()));
        yaml.set("storage.file", "new.db");
        var failure = assertThrows(IllegalStateException.class, () -> config.requireReloadable(parse()));
        assertTrue(failure.getMessage().contains("storage.file"));
        for (String invalid : List.of("../mcagora.db", "/tmp/mcagora.db", "config.yml", "")) {
            yaml.set("storage.file", invalid);
            assertThrows(IllegalStateException.class, this::parse);
        }
    }
}
