package dev.mcagora;

import dev.mcagora.backup.BackupService;
import dev.mcagora.cache.DataCache;
import dev.mcagora.command.BalanceCommand;
import dev.mcagora.command.GAdminCommand;
import dev.mcagora.command.GuildCommand;
import dev.mcagora.command.Prompts;
import dev.mcagora.config.Messages;
import dev.mcagora.config.PluginConfig;
import dev.mcagora.db.Database;
import dev.mcagora.db.Schema;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.CoinItem;
import dev.mcagora.economy.Ledger;
import dev.mcagora.guild.GuildService;
import dev.mcagora.gui.GuildGuiListener;
import dev.mcagora.gui.GuildPanel;
import dev.mcagora.listener.PlayerListener;
import dev.mcagora.task.FundWarnService;
import dev.mcagora.task.ScheduledTasks;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * McAgora — 公会 + 货币基座（Phase 1）。
 * 装配顺序：配置 → SQLite(WAL) → Schema 迁移 → 缓存全量加载 → 命令/监听/任务。
 */
public final class McAgoraPlugin extends JavaPlugin {

    private volatile PluginConfig config;
    private Messages messages;
    private DataCache cache;
    private Database db;
    private WriteQueue queue;
    private Ledger ledger;
    private GuildService guilds;
    private CoinItem coinItem;
    private Prompts prompts;
    private GuildCommand guildCommand;
    private BalanceCommand balanceCommand;
    private GAdminCommand gadminCommand;
    private GuildPanel gui;
    private BackupService backup;
    private FundWarnService fundWarn;
    private ScheduledTasks tasks;
    private Scheduler scheduler;

    /** 主线程调度门面：所有异步回调经此回到主线程。 */
    public static final class Scheduler {
        private final JavaPlugin plugin;

        private Scheduler(JavaPlugin plugin) {
            this.plugin = plugin;
        }

        public void sync(Runnable r) {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, r);
        }

        public void run(Player player, Runnable r) {
            sync(r);
        }
    }

    @Override
    public void onEnable() {
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        saveDefaultConfig();
        File messagesFile = new File(getDataFolder(), "messages.yml");
        if (!messagesFile.exists()) saveResource("messages.yml", false);
        reloadConfig();
        config = PluginConfig.load(this);
        messages = Messages.load(this);
        cache = new DataCache();
        prompts = new Prompts();
        scheduler = new Scheduler(this);

        try {
            db = Database.open(config.dbFile(), 2);
        } catch (Exception | LinkageError e) {
            // LinkageError 需显式捕获：native 驱动加载失败抛的是 Error 而非 Exception
            getLogger().severe("无法打开 SQLite 数据库: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        queue = new WriteQueue(db, getLogger());
        try {
            long now = System.currentTimeMillis();
            queue.joinNow(conn -> {
                Schema.migrate(db, now);
                return Result.success(null);
            });
        } catch (Exception e) {
            getLogger().severe("Schema 迁移失败: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        ledger = new Ledger(db, queue, cache, getLogger());
        guilds = new GuildService(db, queue, cache, () -> config.rules());
        try {
            guilds.loadCacheNow();
        } catch (Exception e) {
            getLogger().severe("缓存加载失败: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        coinItem = new CoinItem(this, () -> config);
        gui = new GuildPanel(this);
        backup = new BackupService(this);
        fundWarn = new FundWarnService(this);

        guildCommand = new GuildCommand(this);
        balanceCommand = new BalanceCommand(this);
        gadminCommand = new GAdminCommand(this);
        register("balance", balanceCommand);
        register("guild", guildCommand);
        register("gadmin", gadminCommand);

        getServer().getPluginManager().registerEvents(new GuildGuiListener(this), this);
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);

        tasks = new ScheduledTasks(this);
        tasks.start();

        getLogger().info("McAgora enabled on " + getServer().getVersion()
                + " (db=" + config.dbFile().getFileName() + ")");
    }

    private void register(String name, Object executor) {
        var cmd = getCommand(name);
        if (cmd == null) {
            getLogger().severe("plugin.yml 缺少命令: " + name);
            return;
        }
        if (executor instanceof org.bukkit.command.TabExecutor te) {
            cmd.setExecutor(te);
            cmd.setTabCompleter(te);
        }
    }

    @Override
    public void onDisable() {
        if (tasks != null) tasks.stop();
        // 停服前把在线玩家 last_seen 落库（会长离线判定依据）
        if (queue != null && db != null) {
            long now = System.currentTimeMillis();
            for (Player p : Bukkit.getOnlinePlayers()) {
                try {
                    queue.joinNow(conn -> {
                        Ledger.touchAccount(conn, p.getUniqueId(), p.getName(), now);
                        return Result.success(null);
                    });
                } catch (Exception e) {
                    getLogger().warning("flush last_seen failed for " + p.getName() + ": " + e);
                }
            }
            queue.close();
        }
        if (db != null) {
            try {
                db.close();
            } catch (SQLException e) {
                getLogger().warning("db close: " + e);
            }
        }
        getLogger().info("McAgora disabled");
    }

    /** /gadmin reload：重读 config.yml 与 messages.yml（数据库内的公会抽成不变）。 */
    public void reloadAll() {
        reloadConfig();
        config = PluginConfig.load(this);
        messages.reload();
    }

    public String formatDate(long epochMillis) {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
                .withZone(config.timezone());
        return fmt.format(Instant.ofEpochMilli(epochMillis));
    }

    /** 按名字解析已知玩家：先在线，后缓存（历史进服玩家）。 */
    public dev.mcagora.cache.Views.AccountView resolveKnownPlayer(String name) {
        Player online = getServer().getPlayerExact(name);
        if (online != null) return cache.account(online.getUniqueId());
        return cache.accountByName(name);
    }

    // ---------- 访问器 ----------

    public PluginConfig config() { return config; }
    public Messages messages() { return messages; }
    public DataCache cache() { return cache; }
    public Database db() { return db; }
    public WriteQueue queue() { return queue; }
    public Ledger ledger() { return ledger; }
    public GuildService guilds() { return guilds; }
    public CoinItem coinItem() { return coinItem; }
    public Prompts prompts() { return prompts; }
    public GuildCommand guildCommand() { return guildCommand; }
    public GuildPanel gui() { return gui; }
    public BackupService backup() { return backup; }
    public FundWarnService fundWarn() { return fundWarn; }
    public Scheduler scheduler() { return scheduler; }
}
