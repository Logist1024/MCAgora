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
import dev.mcagora.command.WebCommand;
import dev.mcagora.config.Messages;
import dev.mcagora.config.PluginConfig;
import dev.mcagora.db.Database;
import dev.mcagora.db.Schema;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.CoinItem;
import dev.mcagora.economy.Ledger;
import dev.mcagora.guild.GuildService;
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
import dev.mcagora.special.SpecialCatalog;
import dev.mcagora.special.SpecialItemListener;
import dev.mcagora.special.SpecialItemService;
import dev.mcagora.task.DailyService;
import dev.mcagora.task.FundWarnService;
import dev.mcagora.task.ScheduledTasks;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Result;
import dev.mcagora.web.PluginWebApi;
import dev.mcagora.web.TokenService;
import dev.mcagora.web.WebServer;
import dev.mcagora.web.WebSupport;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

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
    private volatile SpecialCatalog specialCatalog;
    private volatile dev.mcagora.market.ItemNames itemNames;
    private SpecialItemService specials;
    private TokenService webTokens;
    private WebSupport.SessionManager webSessions;
    private WebSupport.ConfirmTokens webConfirms;
    private WebServer webServer;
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
    private WebCommand webCommand;
    private SpecialItemListener specialListener;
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
        syncConfig("config.yml");
        reloadConfig();
        config = PluginConfig.load(this);
        syncConfig("messages.yml");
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
        itemNames = loadItemNames();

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
        // Phase 4：特殊物品 + 网页
        specialCatalog = loadSpecialCatalog();
        specialListener = new SpecialItemListener(this);
        SpecialItemService.ItemEncoder encoder = new SpecialItemService.ItemEncoder() {
            @Override
            public byte[] encode(dev.mcagora.special.SpecialCatalog.Entry entry, int qty,
                                 String itemName) {
                // 编码在调用方主线程执行；特殊物品为确定性模板（材质/名称/lore/CMD/PDC）
                var stack = specialListener.build(entry, 1);
                return dev.mcagora.market.ItemCodec.encode(McAgoraPlugin.this, stack);
            }

            @Override
            public String itemName(dev.mcagora.special.SpecialCatalog.Entry entry) {
                return dev.mcagora.market.ItemCodec.nameOf(
                        specialListener.build(entry, 1));
            }
        };
        specials = new SpecialItemService(db, queue, () -> specialCatalog, encoder);
        getServer().getPluginManager().registerEvents(specialListener, this);
        webCommand = new WebCommand(this);
        register("web", webCommand);
        webTokens = new TokenService(queue, () -> config.web().tokenDays());
        webSessions = new WebSupport.SessionManager(config.web().sessionHours() * 3_600_000L);
        webConfirms = new WebSupport.ConfirmTokens(60_000L);
        PluginWebApi webApi = new PluginWebApi(this, webTokens, webConfirms,
                () -> config.web().modules());
        startWeb(webApi);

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
        if (webServer != null) {
            webServer.stop();
            webServer = null;
        }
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

    /** /gadmin reload：重读 config.yml、messages.yml、shop.yml、special-items.yml、item-names.yml（数据库内数据不变）。 */
    public void reloadAll() {
        syncConfig("config.yml");
        reloadConfig();
        config = PluginConfig.load(this);
        syncConfig("messages.yml");
        messages.reload();
        shopCatalog = loadShopCatalog();
        specialCatalog = loadSpecialCatalog();
        itemNames = loadItemNames();
    }

    /**
     * 配置文件补写缺失键（D-037）：老版本用户的文件缺新键时，按 jar 内默认值补进文件，已有的键不动。
     * 文件不存在时先整份生成。补写失败不影响运行（缺键仍用内置默认）。
     */
    private void syncConfig(String fileName) {
        File file = new File(getDataFolder(), fileName);
        if (!file.exists()) saveResource(fileName, false);
        try (var in = getResource(fileName)) {
            if (in == null) return;
            List<String> added = dev.mcagora.config.ConfigSync.mergeMissing(file,
                    new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if (!added.isEmpty()) {
                getLogger().info("[config] " + fileName + " 补写 " + added.size()
                        + " 个缺失配置项（已有配置未改动）");
            }
        } catch (Exception e) {
            getLogger().warning("[config] " + fileName
                    + " 缺失配置项补写失败（本次加载可能只使用 jar 内置默认值）: " + e);
        }
    }

    /** 物品中文名对照表：数据目录 item-names.yml 优先，缺省从 jar 提取（D-036）。 */
    private dev.mcagora.market.ItemNames loadItemNames() {
        syncConfig("item-names.yml");
        dev.mcagora.market.ItemNames names =
                dev.mcagora.market.ItemNames.load(new File(getDataFolder(), "item-names.yml"));
        getLogger().info("[web] 物品中文名对照表 " + names.size() + " 条");
        return names;
    }

    /** 商店目录加载：数据目录 shop.yml 优先，缺省从 jar 提取（§4.2）；缺失的新键先补写（D-037）。 */
    private ShopCatalog loadShopCatalog() {
        File file = new File(getDataFolder(), "shop.yml");
        if (!file.exists()) {
            try {
                saveResource("shop.yml", false);
            } catch (IllegalArgumentException ignored) {
                // 已存在时的竞态
            }
        }
        syncConfig("shop.yml");
        YamlConfiguration yaml;
        try {
            yaml = YamlConfiguration.loadConfiguration(file);
            if (yaml.getConfigurationSection("categories") == null) {
                try (var in = getResource("shop.yml")) {
                    YamlConfiguration def = new YamlConfiguration();
                    def.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    yaml = def;
                }
            }
        } catch (Exception e) {
            getLogger().warning("[shop] shop.yml 解析失败，使用内置默认: " + e);
            try (var in = getResource("shop.yml")) {
                yaml = new YamlConfiguration();
                yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (Exception e2) {
                yaml = new YamlConfiguration();
            }
        }
        ShopCatalog catalog = new ShopCatalog(yaml);
        getLogger().info("[shop] 目录加载：分类 " + catalog.categories().size()
                + "，商品 " + catalog.all().size() + " 项");
        return catalog;
    }

    /** 特殊物品目录加载：数据目录 special-items.yml 优先，缺省从 jar 提取（§6/§8.9）；缺失的新键先补写（D-037）。 */
    private SpecialCatalog loadSpecialCatalog() {
        File file = new File(getDataFolder(), "special-items.yml");
        if (!file.exists()) {
            try {
                saveResource("special-items.yml", false);
            } catch (IllegalArgumentException ignored) {
            }
        }
        syncConfig("special-items.yml");
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        if (yaml.getConfigurationSection("items") == null) {
            try (var in = getResource("special-items.yml")) {
                YamlConfiguration def = new YamlConfiguration();
                def.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                yaml = def;
            } catch (Exception e) {
                getLogger().warning("[special] 内置目录读取失败: " + e);
            }
        }
        SpecialCatalog catalog = new SpecialCatalog(yaml);
        getLogger().info("[special] 目录加载：" + catalog.all().size() + " 件特殊物品");
        return catalog;
    }

    /** 内嵌网页服务启动（§11.6/D-023：监听地址安全规则不满足即拒绝）。 */
    private void startWeb(PluginWebApi api) {
        var web = config.web();
        if (!web.enabled()) {
            getLogger().info("[web] 网页服务已关闭（web.enabled=false）");
            return;
        }
        try {
            javax.net.ssl.SSLContext tls = null;
            boolean tlsEnabled = web.tlsEnabled();
            if (tlsEnabled) {
                char[] pass = web.tlsPassword().toCharArray();
                var keyStore = java.security.KeyStore.getInstance("PKCS12");
                try (var in = Files.newInputStream(java.nio.file.Path.of(web.tlsKeystore()))) {
                    keyStore.load(in, pass);
                }
                var kmf = javax.net.ssl.KeyManagerFactory.getInstance(
                        javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(keyStore, pass);
                tls = javax.net.ssl.SSLContext.getInstance("TLS");
                tls.init(kmf.getKeyManagers(), null, null);
            }
            var limiter = new WebSupport.LoginRateLimiter(web.maxFailures(),
                    web.windowMinutes() * 60_000L, web.lockMinutes() * 60_000L);
            webServer = WebServer.start(web.bind(), web.port(), api, webSessions, limiter,
                    tlsEnabled, tls, web.trustProxy(), web.allowPlainHttp(),
                    web.maxBodyBytes());
            getLogger().info("[web] 网页服务已启动：http" + (tlsEnabled ? "s" : "") + "://"
                    + web.bind() + ":" + webServer.port() + "（token 用法见 /web）");
        } catch (IllegalArgumentException e) {
            getLogger().severe("[web] " + e.getMessage());
        } catch (Exception e) {
            getLogger().severe("[web] 网页服务启动失败: " + e);
        }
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
    public SpecialCatalog specialCatalog() { return specialCatalog; }
    public dev.mcagora.market.ItemNames itemNames() { return itemNames; }
    public SpecialItemService specials() { return specials; }
    public SpecialItemListener specialListener() { return specialListener; }
    public TokenService webTokens() { return webTokens; }
    public WebSupport.SessionManager webSessions() { return webSessions; }
    public WebCommand webCommand() { return webCommand; }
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
