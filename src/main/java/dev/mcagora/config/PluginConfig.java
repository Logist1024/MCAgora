package dev.mcagora.config;

import dev.mcagora.guild.GuildRules;
import dev.mcagora.land.LandRules;
import dev.mcagora.market.MarketRules;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** config.yml 的类型化视图（reload 后重建）。 */
public record PluginConfig(
        ZoneId timezone,
        BigDecimal coinRate,
        long startingBalanceCents,
        Material coinMaterial,
        int coinCustomModelData,
        String coinName,
        List<String> coinLore,
        GuildRules rules,
        LandRules land,
        MarketRules market,
        boolean dropsEnabled,
        int dropsNormalMin,
        int dropsNormalMax,
        int dropsEliteMin,
        int dropsEliteMax,
        List<String> dropsEliteTypes,
        int dropsMaxDistanceBlocks,
        long fundWarnThresholdCents,
        boolean backupEnabled,
        LocalTime backupTime,
        int backupKeep,
        Path dbFile) {

    public static PluginConfig load(JavaPlugin plugin) {
        FileConfiguration c = plugin.getConfig();
        ZoneId tz = ZoneId.of(c.getString("timezone", "Asia/Shanghai"));

        BigDecimal rate = new BigDecimal(c.getString("economy.coin-to-balance-rate", "1.0"));
        long starting = dev.mcagora.util.Money.roundCents(
                new BigDecimal(c.getString("economy.starting-balance", "0.00")));

        Material mat = Material.matchMaterial(c.getString("coin-item.material", "GOLD_NUGGET"));
        if (mat == null) mat = Material.GOLD_NUGGET;
        int cmd = c.getInt("coin-item.custom-model-data", 20260101);
        String name = c.getString("coin-item.name", "&6金币");
        List<String> lore = c.getStringList("coin-item.lore");

        GuildRules rules = new GuildRules(
                c.getInt("guild.name-min", 2),
                c.getInt("guild.name-max", 12),
                c.getInt("guild.tag-min", 2),
                c.getInt("guild.tag-max", 5),
                c.getInt("guild.max-members", 30),
                c.getInt("guild.officer-limit", 5),
                c.getLong("guild.invite-expire-minutes", 5L) * 60_000L,
                c.getBoolean("guild.kick-cooldown.enabled", true),
                c.getLong("guild.kick-cooldown.hours", 24L) * 3_600_000L,
                c.getLong("guild.leader-offline-days", 30L),
                c.getLong("guild.leader-offline-warn-days", 7L),
                new BigDecimal(c.getString("guild.default-officer-fee", "0.002")),
                new BigDecimal(c.getString("guild.default-member-fee", "0.005")));

        long threshold = dev.mcagora.util.Money.roundCents(
                new BigDecimal(c.getString("fund.warn-threshold", "360.00")));

        // land 节（§5/§8.8）：金额以分存储
        LandRules land = new LandRules(
                c.getBoolean("land.world.enabled", true),
                c.getString("land.world.name", "mcagora_land"),
                c.getLong("land.world.seed", 0L),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("land.rent.normal-per-day", "20.00"))),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("land.rent.premium-per-day", "60.00"))),
                c.getInt("land.limits.normal-per-guild", 3),
                c.getInt("land.limits.premium-per-guild", 1),
                c.getInt("land.limits.prepaid-days-max", 30),
                c.getInt("land.limits.grace-days", 3),
                c.getBoolean("land.auto-renew-default", true),
                c.getInt("land.warn-multiplier-days", 3),
                c.getBoolean("land.op-bypass", true));

        // market/tasks/daily 节（§4/§8.3~8.7，Phase 3）
        MarketRules market = new MarketRules(
                (int) Math.round(new BigDecimal(c.getString("market.base-tax", "0.05"))
                        .movePointRight(3).doubleValue()),
                c.getInt("market.max-listings", 10),
                c.getLong("market.listing-hours", 48L),
                c.getInt("market.mail-capacity", 36),
                new BigDecimal(c.getString("shop.sell-rate", "0.60")).doubleValue(),
                c.getInt("tasks.gather-target", 64),
                c.getInt("tasks.kill-target", 16),
                c.getInt("tasks.trade-target", 1),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("tasks.reward-gather", "30.00"))),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("tasks.reward-kill", "40.00"))),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("tasks.reward-trade", "30.00"))),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("tasks.bonus-all", "50.00"))),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("daily.checkin-reward", "20.00"))),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("daily.checkin-streak-7", "100.00"))),
                c.getInt("daily.checkin-streak-days", 7),
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("daily.online-reward", "10.00"))),
                c.getInt("daily.online-interval-minutes", 30) * 60,
                dev.mcagora.util.Money.roundCents(
                        new BigDecimal(c.getString("daily.online-daily-cap", "80.00"))));

        // 打怪掉落（§8.7）
        boolean dropsEnabled = c.getBoolean("drops.enabled", true);
        int normalMin = c.getInt("drops.normal-min", 1);
        int normalMax = c.getInt("drops.normal-max", 3);
        int eliteMin = c.getInt("drops.elite-min", 10);
        int eliteMax = c.getInt("drops.elite-max", 20);
        List<String> eliteTypes = new ArrayList<>(c.getStringList("drops.elite-types"));
        if (eliteTypes.isEmpty()) {
            eliteTypes = List.of("WITHER", "WARDEN", "ELDER_GUARDIAN", "RAVAGER", "EVOKER");
        }
        int dropRange = c.getInt("drops.max-distance", 16);

        boolean backupEnabled = c.getBoolean("backup.enabled", true);
        LocalTime backupTime;
        try {
            backupTime = LocalTime.parse(c.getString("backup.time", "04:00"));
        } catch (Exception e) {
            backupTime = LocalTime.of(4, 0);
        }
        int keep = Math.max(1, c.getInt("backup.keep", 7));

        Path dbFile = plugin.getDataFolder().toPath().resolve(c.getString("storage.file", "mcagora.db"));
        return new PluginConfig(tz, rate, starting, mat, cmd, name, lore, rules, land, market,
                dropsEnabled, normalMin, normalMax, eliteMin, eliteMax, eliteTypes, dropRange,
                threshold, backupEnabled, backupTime, keep, dbFile);
    }

    public boolean validateName(String name) {
        int len = name.codePointCount(0, name.length());
        return len >= rules().nameMin() && len <= rules().nameMax();
    }

    public boolean validateTag(String tag) {
        int len = tag.codePointCount(0, tag.length());
        if (len < rules().tagMin() || len > rules().tagMax()) return false;
        for (int i = 0; i < tag.length(); i++) {
            char ch = tag.charAt(i);
            if (!(Character.isLetterOrDigit(ch) && ch < 128)) return false;
        }
        return true;
    }

    public String feePermilleText(int permille) {
        // 2 → "0.002"，0 → "0"，50 → "0.05"
        return BigDecimal.valueOf(permille, 3).stripTrailingZeros().toPlainString();
    }

    public String materialName() {
        return coinMaterial().name().toLowerCase(Locale.ROOT);
    }
}
