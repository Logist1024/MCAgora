package dev.mcagora;

import dev.mcagora.backup.BackupService;
import dev.mcagora.cache.DataCache;
import dev.mcagora.command.BalanceCommand;
import dev.mcagora.command.DailyCommand;
import dev.mcagora.command.GAdminCommand;
import dev.mcagora.command.GuildCommand;
import dev.mcagora.command.LandCommand;
import dev.mcagora.command.MailCommand;
import dev.mcagora.command.MarketCommand;
import dev.mcagora.command.Prompts;
import dev.mcagora.command.ShopCommand;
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
import dev.mcagora.gui.LandMapPanel;
import dev.mcagora.gui.MailGui;
import dev.mcagora.gui.MarketGui;
import dev.mcagora.gui.MenuListener;
import dev.mcagora.gui.ShopGui;
import dev.mcagora.gui.TasksGui;
import dev.mcagora.land.LandReleaseFlow;
import dev.mcagora.land.LandService;
import dev.mcagora.land.LandWorld;
import dev.mcagora.listener.CombatDropListener;
import dev.mcagora.listener.PlayerListener;
import dev.mcagora.listener.TaskProgressListener;
import dev.mcagora.market.DeliveryFlow;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.market.ItemCodec;
import dev.mcagora.market.MarketService;
import dev.mcagora.market.RealFundPool;
import dev.mcagora.shop.ShopCatalog;
import dev.mcagora.task.DailyService;
import dev.mcagora.task.FundWarnService;
import dev.mcagora.task.ScheduledTasks;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * McAgora — 公会 + 货币基座（P1）+ 领地（P2）+ 商店/市场/任务/邮箱（P3）。
 * 装配顺序：配置 → SQLite(WAL) → Schema 迁移 → 缓存全量加载（公会/领地/市场）
 * → 领地世界 + 启动对账（租约释放/未投递物品/日结补跑）→ 命令/监听/任务。
 */
public final class McAgoraPlugin extends JavaPlugin {

    private volatile PluginConfig config;
    private Messages messages;
    private DataCache cache;
    private Database db;
    private WriteQueue queue;
    private Ledger ledger;
    private GuildService guilds;
    private LandService land;
    private World landWorld;
    private DeliveryService delivery;
    private MarketService market;
    private TaskService taskService;
    private DailyService daily;
    private volatile ShopCatalog shopCatalog;
    private CoinItem coinItem;
    private Prompts prompts;
    private GuildCommand guildCommand;
    private BalanceCommand balanceCommand;
    private GAdminCommand gadminCommand;
    private LandCommand landCommand;
    private ShopCommand shopCommand;
    private MarketCommand marketCommand;
    private MailCommand mailCommand;
    private DailyCommand dailyCommand;
    private GuildPanel gui;
    private LandMapPanel landMap;
    private ShopGui shopGui;
    private MarketGui marketGui;
    private MailGui mailGui;
    private TasksGui tasksGui;
    private TaskProgressListener taskProgress;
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
        land = new LandService(db, queue, () -> config.land(), () -> config.timezone(),
                cache::putGuild);
        try {
            guilds.loadCacheNow();
            land.loadCacheNow();
        } catch (Exception e) {
            getLogger().severe("缓存加载失败: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // 领地世界（§5.2）：启动即创建，边界 2000×2000
        if (config.land().worldEnabled()) {
            landWorld = LandWorld.ensure(this);
        }

        // 启动对账（决策 D-006/D-007）：RELEASING 中间态重放清理；解散公会残留租约补释放
        long bootNow = System.currentTimeMillis();
        land.reconcileOnBoot(bootNow).thenAccept(plots -> {
            getLogger().info("[land] 启动对账：待清容器地块 " + plots.size() + " 块");
            for (int plot : plots) {
                LandReleaseFlow.clearAndComplete(this, plot);
            }
        });
        // 错过的日结补跑（§5.5：依据持久化 last_settled_day，幂等）
        land.settleAll(bootNow).whenComplete((report, t) -> scheduler.sync(() -> {
            if (t != null) {
                getLogger().warning("[land] 启动日结失败: " + t);
                return;
            }
            dev.mcagora.land.LandNotifier.dispatch(this, report.notices());
            for (int plot : report.plotsToClear()) {
                LandReleaseFlow.clearAndComplete(this, plot);
            }
        }));

        coinItem = new CoinItem(this, () -> config);
        gui = new GuildPanel(this);
        landMap = new LandMapPanel(this);
        shopGui = new ShopGui(this);
        marketGui = new MarketGui(this);
        mailGui = new MailGui(this);
        tasksGui = new TasksGui(this);
        backup = new BackupService(this);
        fundWarn = new FundWarnService(this);

        // Phase 3 服务
        delivery = new DeliveryService(db, queue, () -> config.market());
        RealFundPool fundPool = new RealFundPool();
        market = new MarketService(db, queue, cache, () -> config.market(), fundPool,
                (conn, buyer, seller, now) -> TaskService.progressTrade(conn, buyer, seller,
                        now, config.market(), config.timezone()));
        taskService = new TaskService(db, queue, () -> config.market(),
                () -> config.timezone(), cache);
        daily = new DailyService(db, queue, () -> config.market(), () -> config.timezone(), cache);
        try {
            market.loadCacheNow();
        } catch (Exception e) {
            getLogger().severe("市场缓存加载失败: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        shopCatalog = loadShopCatalog();

        guildCommand = new GuildCommand(this);
        balanceCommand = new BalanceCommand(this);
        gadminCommand = new GAdminCommand(this);
        landCommand = new LandCommand(this);
        shopCommand = new ShopCommand(this, () -> shopCatalog);
        marketCommand = new MarketCommand(this);
        mailCommand = new MailCommand(this);
        dailyCommand = new DailyCommand(this);
        register("balance", balanceCommand);
        register("guild", guildCommand);
        register("gadmin", gadminCommand);
        register("land", landCommand);
        register("shop", shopCommand);
        register("market", marketCommand);
        register("mail", mailCommand);
        register("checkin", dailyCommand);
        register("tasks", dailyCommand);

        getServer().getPluginManager().registerEvents(new GuildGuiListener(this), this);
        getServer().getPluginManager().registerEvents(new MenuListener(this), this);
        getServer().getPluginManager().registerEvents(new dev.mcagora.land.LandListener(this), this);
        taskProgress = new TaskProgressListener(this);
        getServer().getPluginManager().registerEvents(taskProgress, this);
        getServer().getPluginManager().registerEvents(new CombatDropListener(this), this);
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);

        // 发货统一模式：启动对账未投递记录（§任务书 P3）
        DeliveryFlow.reconcileOnBoot(this);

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

    /** /gadmin reload：重读 config.yml、messages.yml 与 shop.yml（数据库内数据不变）。 */
    public void reloadAll() {
        reloadConfig();
        config = PluginConfig.load(this);
        messages.reload();
        shopCatalog = loadShopCatalog();
    }

    /** 商店目录加载：数据目录 shop.yml 优先，缺省从 jar 提取（§4.2）。 */
    private ShopCatalog loadShopCatalog() {
        File file = new File(getDataFolder(), "shop.yml");
        if (!file.exists()) {
            try {
                saveResource("shop.yml", false);
            } catch (IllegalArgumentException ignored) {
                // 已存在时的竞态
            }
        }
        YamlConfiguration yaml;
        try {
            yaml = YamlConfiguration.loadConfiguration(file);
            if (yaml.getConfigurationSection("categories") == null) {
                try (var reader = new InputStreamReader(
                        getResource("shop.yml"), StandardCharsets.UTF_8)) {
                    YamlConfiguration def = new YamlConfiguration();
                    def.loadFromString(new String(reader.readAllBytes(), StandardCharsets.UTF_8));
                    yaml = def;
                }
            }
        } catch (Exception e) {
            getLogger().warning("[shop] shop.yml 解析失败，使用内置默认: " + e);
            try (var reader = new InputStreamReader(
                    getResource("shop.yml"), StandardCharsets.UTF_8)) {
                yaml = new YamlConfiguration();
                yaml.loadFromString(new String(reader.readAllBytes(), StandardCharsets.UTF_8));
            } catch (Exception e2) {
                yaml = new YamlConfiguration();
            }
        }
        ShopCatalog catalog = new ShopCatalog(yaml);
        getLogger().info("[shop] 目录加载：分类 " + catalog.categories().size()
                + "，商品 " + catalog.all().size() + " 项");
        return catalog;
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
    public LandService land() { return land; }
    public World landWorld() { return landWorld; }
    public DeliveryService delivery() { return delivery; }
    public MarketService market() { return market; }
    public TaskService tasks() { return taskService; }
    public DailyService daily() { return daily; }
    public ShopCatalog shopCatalog() { return shopCatalog; }
    public CoinItem coinItem() { return coinItem; }
    public Prompts prompts() { return prompts; }
    public GuildCommand guildCommand() { return guildCommand; }
    public LandCommand landCommand() { return landCommand; }
    public ShopCommand shopCommand() { return shopCommand; }
    public MarketCommand marketCommand() { return marketCommand; }
    public MailCommand mailCommand() { return mailCommand; }
    public DailyCommand dailyCommand() { return dailyCommand; }
    public GuildPanel gui() { return gui; }
    public LandMapPanel landMap() { return landMap; }
    public ShopGui shopGui() { return shopGui; }
    public MarketGui marketGui() { return marketGui; }
    public MailGui mailGui() { return mailGui; }
    public TasksGui tasksGui() { return tasksGui; }
    public TaskProgressListener taskProgress() { return taskProgress; }
    public BackupService backup() { return backup; }
    public FundWarnService fundWarn() { return fundWarn; }
    public Scheduler scheduler() { return scheduler; }
}
