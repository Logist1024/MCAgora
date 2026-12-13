package com.mcagora.core;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.time.ZoneId;

/**
 * 配置管理：§8 数值总表全部来自 config.yml，代码零硬编码（§12 纪律）。
 * P1 行为涉及的段落（global/guild/economy/currency/audit/backup/storage）强类型化；
 * 其余段落（shop/market/daily/drops/land/special-items/web）已在 config 留值，后续 Phase 接入。
 */
public final class ConfigManager {

    private final JavaPlugin plugin;
    private final Values v = new Values();

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    /** 重载（/gadmin reload 调用）。 */
    public void reload() {
        FileConfiguration c = plugin.getConfig();
        v.timezone = c.getString("global.timezone", "Asia/Shanghai");

        v.maxMembers = c.getInt("guild.max-members", 30);
        v.maxOfficers = c.getInt("guild.max-officers", 5);
        v.nameMin = c.getInt("guild.name-min-length", 2);
        v.nameMax = c.getInt("guild.name-max-length", 12);
        v.tagMin = c.getInt("guild.tag-min-length", 2);
        v.tagMax = c.getInt("guild.tag-max-length", 5);
        v.inviteExpireSeconds = c.getInt("guild.invite-expire-seconds", 300);
        v.kickCooldownEnabled = c.getBoolean("guild.kick-cooldown-enabled", true);
        v.kickCooldownHours = c.getInt("guild.kick-cooldown-hours", 24);
        v.leaderAutoTransferDays = c.getInt("guild.leader-auto-transfer-days", 30);
        v.leaderWarnOfflineDays = c.getInt("guild.leader-warn-offline-days", 7);

        v.treasuryWarningCents = goldToCents(c.getDouble("economy.treasury-warning-gold", 360.0));
        v.commissionLeaderMilli = rateMilli(c.getDouble("economy.commission-leader-default", 0.0));
        v.commissionOfficerMilli = rateMilli(c.getDouble("economy.commission-officer-default", 0.002));
        v.commissionMemberMilli = rateMilli(c.getDouble("economy.commission-member-default", 0.005));
        v.commissionMinMilli = rateMilli(c.getDouble("economy.commission-min", 0.0));
        v.commissionMaxMilli = rateMilli(c.getDouble("economy.commission-max", 0.05));
        v.commissionStepMilli = rateMilli(c.getDouble("economy.commission-step", 0.001));
        v.marketBaseTaxMilli = rateMilli(c.getDouble("economy.market-base-tax", 0.05));
        v.marketTotalTaxCapMilli = rateMilli(c.getDouble("economy.market-total-tax-cap", 0.10));

        v.coinExchangeRate = c.getDouble("currency.coin-exchange-rate", 1.0);
        String mat = c.getString("currency.coin-item-material", "GOLD_NUGGET");
        try {
            v.coinMaterial = Material.valueOf(mat.toUpperCase());
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("未知金币材质 " + mat + "，回退 GOLD_NUGGET");
            v.coinMaterial = Material.GOLD_NUGGET;
        }
        v.coinDisplayName = c.getString("currency.coin-item-display-name", "金币");
        v.coinCustomModelData = c.getInt("currency.coin-item-custom-model-data", 26102);

        v.auditRetentionDays = c.getInt("audit.retention-days", 90);
        v.backupHour = c.getInt("backup.hour", 4);
        v.backupKeep = c.getInt("backup.keep", 7);
        v.storageFile = c.getString("storage.file", "data/mcagora.db");
        v.autoRenewDefault = c.getBoolean("land.auto-renew-default", true);
    }

    /** 服务器时区。 */
    public ZoneId timezone() {
        try {
            return ZoneId.of(v.timezone);
        } catch (Exception e) {
            return ZoneId.of("Asia/Shanghai");
        }
    }

    public int maxMembers() { return v.maxMembers; }
    public int maxOfficers() { return v.maxOfficers; }
    public int nameMinLength() { return v.nameMin; }
    public int nameMaxLength() { return v.nameMax; }
    public int tagMinLength() { return v.tagMin; }
    public int tagMaxLength() { return v.tagMax; }
    public int inviteExpireSeconds() { return v.inviteExpireSeconds; }
    public boolean kickCooldownEnabled() { return v.kickCooldownEnabled; }
    public int kickCooldownHours() { return v.kickCooldownHours; }
    public int leaderAutoTransferDays() { return v.leaderAutoTransferDays; }
    public int leaderWarnOfflineDays() { return v.leaderWarnOfflineDays; }

    public long treasuryWarningCents() { return v.treasuryWarningCents; }
    public int commissionLeaderMilli() { return v.commissionLeaderMilli; }
    public int commissionOfficerMilli() { return v.commissionOfficerMilli; }
    public int commissionMemberMilli() { return v.commissionMemberMilli; }
    public int commissionMinMilli() { return v.commissionMinMilli; }
    public int commissionMaxMilli() { return v.commissionMaxMilli; }
    public int commissionStepMilli() { return v.commissionStepMilli; }
    public int marketBaseTaxMilli() { return v.marketBaseTaxMilli; }
    public int marketTotalTaxCapMilli() { return v.marketTotalTaxCapMilli; }

    public double coinExchangeRate() { return v.coinExchangeRate; }
    public Material coinMaterial() { return v.coinMaterial; }
    public String coinDisplayName() { return v.coinDisplayName; }
    public int coinCustomModelData() { return v.coinCustomModelData; }

    public int auditRetentionDays() { return v.auditRetentionDays; }
    public int backupHour() { return v.backupHour; }
    public int backupKeep() { return v.backupKeep; }
    public String storageFile() { return v.storageFile; }
    public boolean autoRenewDefault() { return v.autoRenewDefault; }

    /** 数据库文件绝对路径。 */
    public File storageFile(File dataFolder) {
        File f = new File(v.storageFile);
        return f.isAbsolute() ? f : new File(dataFolder, v.storageFile);
    }

    /** P1 未消费段落原样返回（后续 Phase 使用，勿删）。 */
    public ConfigurationSection section(String path) {
        return plugin.getConfig().getConfigurationSection(path);
    }

    // ---- 换算辅助 ----
    static long goldToCents(double gold) {
        return Math.round(gold * 100.0);
    }

    static int rateMilli(double rate) {
        return (int) Math.round(rate * 1000.0);
    }

    /** 内部值集。 */
    private static final class Values {
        String timezone;
        int maxMembers, maxOfficers;
        int nameMin, nameMax, tagMin, tagMax;
        int inviteExpireSeconds, kickCooldownHours;
        boolean kickCooldownEnabled;
        int leaderAutoTransferDays, leaderWarnOfflineDays;
        long treasuryWarningCents;
        int commissionLeaderMilli, commissionOfficerMilli, commissionMemberMilli;
        int commissionMinMilli, commissionMaxMilli, commissionStepMilli;
        int marketBaseTaxMilli, marketTotalTaxCapMilli;
        double coinExchangeRate;
        Material coinMaterial;
        String coinDisplayName;
        int coinCustomModelData;
        int auditRetentionDays, backupHour, backupKeep;
        String storageFile;
        boolean autoRenewDefault;
    }
}
