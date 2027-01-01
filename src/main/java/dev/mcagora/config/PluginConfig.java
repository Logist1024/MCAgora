package dev.mcagora.config;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.guild.GuildRules;
import dev.mcagora.land.LandRules;
import dev.mcagora.market.MarketRules;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 运行期配置快照。解析不依赖 Bukkit 世界实例，坐标由主线程入口提供。 */
public record PluginConfig(
        ZoneId timezone,
        GuildRules rules,
        LandRules land,
        MarketRules market,
        boolean dropsEnabled,
        int dropsChancePercent,
        int dropsNormalMin,
        int dropsNormalMax,
        int dropsEliteMin,
        int dropsEliteMax,
        List<String> dropsEliteTypes,
        int dropsMaxDistanceBlocks,
        WebConfig web,
        long fundWarnThresholdCents,
        boolean backupEnabled,
        LocalTime backupTime,
        int backupKeep,
        Path dbFile) {

    public record WebConfig(boolean enabled, String bind, int port, long tokenDays,
                            long sessionHours, int maxFailures, long windowMinutes,
                            long lockMinutes, boolean trustProxy, boolean allowPlainHttp,
                            int maxBodyBytes, boolean tlsEnabled, String tlsKeystore,
                            String tlsPassword, Map<String, String> modules) {
        private WebConfig withModules(Map<String, String> updated) {
            return new WebConfig(enabled, bind, port, tokenDays, sessionHours, maxFailures,
                    windowMinutes, lockMinutes, trustProxy, allowPlainHttp, maxBodyBytes,
                    tlsEnabled, tlsKeystore, tlsPassword, updated);
        }

        @Override public String toString() {
            return "WebConfig[enabled=" + enabled + ", port=" + port + ", modules=" + modules + "]";
        }
    }

    public static PluginConfig load(McAgoraPlugin plugin) {
        Path root = plugin.runtimeFolder();
        YamlConfiguration c = new YamlConfiguration();
        try {
            c.load(root.resolve("config.yml").toFile());
        } catch (Exception e) {
            throw new IllegalStateException("config.yml 解析失败，拒绝加载", e);
        }
        String world = c.getString("land.world.name", "world");
        var loaded = Bukkit.getWorld(world);
        if (loaded == null) throw new IllegalStateException("land.world.name 对应世界尚未加载，拒绝启用领地保护");
        var spawn = loaded.getSpawnLocation();
        var warnings = new ArrayList<String>();
        var config = parse(c, root, spawn.getBlockX(), spawn.getBlockZ(), warnings);
        for (String warning : warnings) plugin.getLogger().warning("[config] " + warning);
        return config;
    }

    static PluginConfig parse(FileConfiguration c, Path root, int spawnX, int spawnZ, List<String> warnings) {
        var v = new ConfigValues(c, warnings);
        if (!c.isString("storage.file")) throw new IllegalStateException("storage.file 缺失或类型错误，拒绝切库");
        Path db = RuntimeFiles.database(root, c.getString("storage.file"));
        int minName = v.number("guild.name-min", 2, 1, 64);
        int minTag = v.number("guild.tag-min", 2, 1, 32);
        GuildRules rules = new GuildRules(
                minName, v.number("guild.name-max", Math.max(12, minName), minName, 64),
                minTag, v.number("guild.tag-max", Math.max(5, minTag), minTag, 32),
                v.number("guild.max-members", 30, 1, 100_000),
                v.number("guild.officer-limit", 5, 0, 100_000),
                v.number("guild.invite-expire-minutes", 5, 1, 525_600) * 60_000L,
                v.flag("guild.kick-cooldown.enabled", true),
                v.number("guild.kick-cooldown.hours", 24, 0, 87_600) * 3_600_000L,
                v.number("guild.leader-offline-days", 30, 1, 36_500),
                v.number("guild.leader-offline-warn-days", 7, 1, 36_500),
                v.rate("guild.default-officer-fee", 2, 50),
                v.rate("guild.default-member-fee", 5, 50));

        int protect = v.number("land.spawn-protect-radius", 16, 0, 30_000_000);
        LandRules land = new LandRules(
                c.getString("land.world.name", "world"), spawnX, spawnZ, protect,
                v.number("land.spawn-rent-radius", Math.max(128, protect), protect, 30_000_000),
                v.cents("land.rent.normal-per-day", 500, true),
                v.cents("land.rent.premium-per-day", 1500, true),
                v.number("land.limits.normal-per-guild", 0, 0, Integer.MAX_VALUE),
                v.number("land.limits.premium-per-guild", 0, 0, Integer.MAX_VALUE),
                v.number("land.limits.prepaid-days-max", 30, 1, 36_500),
                v.number("land.limits.grace-days", 3, 0, 36_500),
                v.flag("land.auto-renew-default", true),
                v.number("land.warn-multiplier-days", 3, 1, 36_500),
                v.flag("land.op-bypass", true));

        MarketRules market = new MarketRules(
                v.rate("market.base-tax", 50, 999).movePointRight(3).intValueExact(),
                v.number("market.max-listings", 10, 1, 100_000),
                v.number("market.listing-hours", 48, 1, 876_000),
                v.number("market.mail-capacity", 36, 1, 100_000),
                v.rate("shop.sell-rate", 600, 1000).doubleValue(),
                v.number("tasks.gather-target", 64, 1, 1_000_000_000),
                v.number("tasks.kill-target", 16, 1, 1_000_000_000),
                v.number("tasks.trade-target", 1, 1, 1_000_000_000),
                v.cents("tasks.reward-gather", 3000, false),
                v.cents("tasks.reward-kill", 4000, false),
                v.cents("tasks.reward-trade", 3000, false),
                v.cents("tasks.bonus-all", 5000, false),
                v.cents("daily.checkin-reward", 2000, false),
                v.cents("daily.checkin-streak-7", 10000, false),
                v.number("daily.checkin-streak-days", 7, 1, 36_500),
                v.cents("daily.online-reward", 1000, true),
                v.number("daily.online-interval-minutes", 30, 1, Integer.MAX_VALUE / 60) * 60,
                v.cents("daily.online-daily-cap", 8000, false));

        int normalMin = v.number("drops.normal-min", 1, 0, 1_000_000);
        int normalMax = v.number("drops.normal-max", Math.max(normalMin, 3), normalMin, 1_000_000);
        int eliteMin = v.number("drops.elite-min", 10, 0, 1_000_000);
        int eliteMax = v.number("drops.elite-max", Math.max(eliteMin, 20), eliteMin, 1_000_000);
        List<String> eliteTypes = List.copyOf(c.getStringList("drops.elite-types"));
        if (eliteTypes.isEmpty()) eliteTypes = List.of("WITHER", "WARDEN", "ELDER_GUARDIAN", "RAVAGER", "EVOKER");

        var modules = new LinkedHashMap<String, String>();
        for (String module : List.of("overview", "guild", "land", "shopmarket")) {
            modules.put(module, v.module("web.modules." + module));
        }
        WebConfig web = new WebConfig(
                v.flag("web.enabled", false), c.getString("web.bind", "127.0.0.1"),
                v.number("web.port", 8080, 1, 65535),
                v.number("web.token-days", 7, 1, 36_500),
                v.number("web.session-hours", 24, 1, 876_000),
                v.number("web.max-failures", 5, 1, 10_000),
                v.number("web.window-minutes", 10, 1, 525_600),
                v.number("web.lock-minutes", 15, 1, 525_600),
                v.flag("web.trust-proxy", false), v.flag("web.allow-plain-http", false),
                v.number("web.max-body-bytes", 65536, 1, 16_777_216),
                v.flag("web.tls.enabled", false), c.getString("web.tls.keystore", ""),
                c.getString("web.tls.password", ""), Map.copyOf(modules));
        return new PluginConfig(v.timezone(), rules, land, market,
                v.flag("drops.enabled", false), v.number("drops.chance-percent", 50, 0, 100),
                normalMin, normalMax, eliteMin, eliteMax,
                eliteTypes, v.number("drops.max-distance", 16, 1, 46_340), web,
                v.cents("fund.warn-threshold", 36_000, false), v.flag("backup.enabled", true),
                v.backupTime(), v.number("backup.keep", 7, 1, 100_000), db);
    }

    public void requireReloadable(PluginConfig updated) {
        if (!dbFile.equals(updated.dbFile)) throw new IllegalStateException("storage.file 更换数据库须重启");
        if (!land.worldName().equals(updated.land.worldName())) throw new IllegalStateException("land.world.name 更换世界须重启");
        if (!timezone.equals(updated.timezone)) throw new IllegalStateException("timezone 变更须重启");
        if (!web.withModules(updated.web.modules).equals(updated.web)) {
            throw new IllegalStateException("web.* 除 modules 外的配置变更须重启");
        }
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
        return BigDecimal.valueOf(permille, 3).stripTrailingZeros().toPlainString();
    }
}
