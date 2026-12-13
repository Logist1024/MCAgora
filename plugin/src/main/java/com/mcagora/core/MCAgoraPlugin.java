package com.mcagora.core;

import com.mcagora.admin.GAdminCommand;
import com.mcagora.backup.BackupManager;
import com.mcagora.command.BalanceCommand;
import com.mcagora.command.GuildChatCommand;
import com.mcagora.command.GuildCommand;
import com.mcagora.economy.BalanceService;
import com.mcagora.economy.CoinItem;
import com.mcagora.gui.GuildPanel;
import com.mcagora.guild.GuildService;
import com.mcagora.guild.TreasuryService;
import com.mcagora.listener.PlayerListener;
import com.mcagora.storage.Database;
import com.mcagora.task.DailyTask;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;
import java.util.logging.Level;

/**
 * MCAgora 插件主类（Phase 1：公会 + 货币基座）。
 *
 * <p>装配顺序：配置 → SQLite(WAL+串行写队列) → 经济/公会服务 → 命令与监听 → 每日任务。
 * 数据库打开失败则禁用自身（fail-fast，§11.2）。</p>
 */
public final class MCAgoraPlugin extends JavaPlugin {

    private ConfigManager config;
    private Database database;
    private CoinItem coinItem;
    private BalanceService balance;
    private GuildService guildService;
    private TreasuryService treasury;
    private BackupManager backup;
    private GuildPanel panel;
    private DailyTask dailyTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        config = new ConfigManager(this);

        // 存储层（唯一硬前置）
        database = new Database(getLogger(), config.storageFile(getDataFolder()));
        try {
            database.open();
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "数据库初始化失败，插件禁用", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // 服务装配
        coinItem = new CoinItem(config.coinMaterial(), config.coinDisplayName(),
                config.coinCustomModelData(), config.coinExchangeRate(), this);
        balance = new BalanceService(this, database, config, coinItem);
        guildService = new GuildService(this, database, config, balance);
        treasury = new TreasuryService(this, database, config, guildService, balance);
        backup = new BackupManager(this, database, config.backupKeep());
        panel = new GuildPanel(this, guildService, treasury, config);

        // 命令注册
        registerCommand("balance", new BalanceCommand(this, balance, coinItem, config));
        registerCommand("guild", new GuildCommand(this, guildService, treasury, panel));
        registerCommand("gchat", new GuildChatCommand(guildService));
        registerCommand("gadmin", new GAdminCommand(this, config, guildService, backup, database, balance));

        // 监听器
        getServer().getPluginManager().registerEvents(new PlayerListener(this, balance, treasury, guildService), this);
        getServer().getPluginManager().registerEvents(panel, this); // 面板点击

        // 每日任务（0 点预警巡检 + 凌晨备份）
        dailyTask = new DailyTask(this, database, config, treasury, backup);
        dailyTask.start();

        getLogger().info("MCAgora Phase 1 已启用：公会 + 货币基座（" + config.timezone() + " 时区，"
                + "预警线 " + com.mcagora.economy.Money.format(config.treasuryWarningCents()) + " 金币）");
    }

    @Override
    public void onDisable() {
        if (dailyTask != null) {
            dailyTask.stop();
        }
        if (database != null) {
            database.close();
        }
        getLogger().info("MCAgora 已关闭");
    }

    private void registerCommand(String name, Object executor) {
        PluginCommand cmd = Objects.requireNonNull(getCommand(name), "plugin.yml 缺少命令: " + name);
        cmd.setExecutor(executor instanceof org.bukkit.command.CommandExecutor ce ? ce : null);
    }

    public ConfigManager configManager() {
        return config;
    }

    public Database database() {
        return database;
    }

    public BalanceService balanceService() {
        return balance;
    }

    public GuildService guildService() {
        return guildService;
    }

    public TreasuryService treasuryService() {
        return treasury;
    }

    public BackupManager backupManager() {
        return backup;
    }
}
