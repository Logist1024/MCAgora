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
import dev.mcagora.config.RuntimeFiles;
import dev.mcagora.db.Database;
import dev.mcagora.db.Schema;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.guild.GuildService;
import dev.mcagora.gui.GuildPanel;
import dev.mcagora.gui.LandMapPanel;
import dev.mcagora.gui.MailGui;
import dev.mcagora.gui.MarketGui;
import dev.mcagora.gui.MenuListener;
import dev.mcagora.gui.ShopGui;
import dev.mcagora.gui.TasksGui;
import dev.mcagora.land.LandService;
import dev.mcagora.listener.CombatDropListener;
import dev.mcagora.listener.PlayerListener;
import dev.mcagora.listener.TaskProgressListener;
import dev.mcagora.market.DeliveryFlow;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.market.ItemCodec;
import dev.mcagora.market.MarketService;
import dev.mcagora.market.RealFundPool;
import dev.mcagora.preview.PreviewMenus;
import dev.mcagora.shop.ShopCatalog;
import dev.mcagora.shop.TradeActions;
import dev.mcagora.application.PlayerHub;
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
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * McAgora — 公会 + 货币（P1）+ 领地（P2，v0.5.0 起为主世界按区块）+ 商店/市场/任务/邮箱（P3）
 * + 特殊物品/网页控制台（P4）。
 * 装配顺序：配置 → SQLite(WAL) → Schema 迁移 → 缓存全量加载（公会/领地/市场）
 * → 主世界领地初始化 + 启动对账（租约释放/未投递物品/日结补跑）→ 命令/监听/任务。
 */
public final class McAgoraPlugin extends JavaPlugin {

    private volatile PluginConfig config;
    private volatile Messages messages;
    private DataCache cache;
    private Database db;
    private WriteQueue queue;
    private Ledger ledger;
    private GuildService guilds;
    private LandService land;
    private DeliveryService delivery;
    private MarketService market;
    private TradeActions trades;
    private PlayerHub playerHub;

    public TradeActions trades() { return trades; }
    public PlayerHub playerHub() { return playerHub; }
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
    private Path runtimeFolder;
    private String profile;
    private PreviewMenus preview;
    private boolean running;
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
        try {
            openStorage();
            long now = System.currentTimeMillis();
            Startup.start(queue, conn -> {
                Schema.migrate(db, now);
                return Result.success(null);
            }, this::initialize, this::activate);
            running = true;
            getLogger().info("McAgora enabled on " + getServer().getVersion()
                    + " (db=" + config.dbFile().getFileName() + ")");
        } catch (Exception | LinkageError e) {
            getLogger().severe("McAgora 启动失败，已停止装配并禁用插件：" + e);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    public Path runtimeFolder() { return runtimeFolder; }

    private void openStorage() throws Exception {
        profile = System.getProperty("mcagora.profile", "production");
        runtimeFolder = RuntimeFiles.directory(getDataFolder().toPath(), profile);
        Files.createDirectories(runtimeFolder);
        getLogger().info("[config] 运行环境：" + profile);
        syncConfig("config.yml");
        config = PluginConfig.load(this);
        syncConfig("messages.yml");
        messages = Messages.load(this);
        cache = new DataCache();
        prompts = new Prompts();
        scheduler = new Scheduler(this);

        db = Database.open(config.dbFile(), 2);
        queue = new WriteQueue(db, getLogger());
    }

    private void initialize() throws Exception {
        ledger = new Ledger(db, queue, cache, getLogger());
        guilds = new GuildService(db, queue, cache, () -> config.rules());
        land = new LandService(db, queue, () -> config.land(), () -> config.timezone(),
                cache::putGuild);
        guilds.loadCacheNow();
        land.loadCacheNow();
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
        market.loadCacheNow();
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
        // Phase 4：特殊物品 + 网页
        specialCatalog = loadSpecialCatalog();
        specialListener = new SpecialItemListener(this);
        SpecialItemService.ItemEncoder encoder = new SpecialItemService.ItemEncoder() {
            @Override
            public byte[] encode(dev.mcagora.special.SpecialCatalog.Entry entry) {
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
        specials = new SpecialItemService(db, queue, () -> specialCatalog, encoder, cache);
        var clock = java.time.Clock.system(config.timezone());
        trades = new TradeActions(this, clock);
        playerHub = new PlayerHub(queue, clock);
        webCommand = new WebCommand(this);
        webTokens = new TokenService(queue, () -> config.web().tokenDays());
        webSessions = new WebSupport.SessionManager(config.web().sessionHours() * 3_600_000L);
        webConfirms = new WebSupport.ConfirmTokens(60_000L);
        // 这里只等待不依赖 Bukkit 回调的队列任务；失败必须阻断入口。
        long bootNow = System.currentTimeMillis();
        Startup.require(delivery.recover(bootNow).get(30, TimeUnit.SECONDS), "投递恢复");
        Startup.require(trades.service().recover().get(30, TimeUnit.SECONDS), "交易恢复");
        var plots = land.reconcileOnBoot(bootNow).get(30, TimeUnit.SECONDS);
        getLogger().info("[land] 启动对账：清理遗留租约 " + plots.size() + " 块（不清容器）");
        var report = land.settleAll(bootNow).get(30, TimeUnit.SECONDS);
        dev.mcagora.land.LandNotifier.dispatch(this, report.notices());
    }

    private void activate() {
        register("balance", balanceCommand);
        register("guild", guildCommand);
        register("gadmin", gadminCommand);
        register("land", landCommand);
        register("shop", shopCommand);
        register("market", marketCommand);
        register("mail", mailCommand);
        register("checkin", dailyCommand);
        register("tasks", dailyCommand);
        preview = PreviewMenus.install(this, profile);
        if ("production".equals(profile)) {
            var command = getCommand("m2menu");
            command.setPermission("mcagora.preview.disabled");
            command.setExecutor((sender, cmd, label, args) -> {
                sender.sendMessage("当前环境未开放样板。");
                return true;
            });
        }
        PluginWebApi webApi = new PluginWebApi(this, webTokens, webConfirms,
                () -> config.web().modules());
        startWeb(webApi);
        if (webServer != null) register("web", webCommand);
        else getCommand("web").setExecutor((sender, cmd, label, args) -> {
            sender.sendMessage("网页服务未启用，请联系管理员。");
            return true;
        });

        getServer().getPluginManager().registerEvents(specialListener, this);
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
    }

    private void register(String name, Object executor) {
        var cmd = getCommand(name);
        if (cmd == null) {
            throw new IllegalStateException("plugin.yml 缺少命令: " + name);
        }
        if (executor instanceof org.bukkit.command.TabExecutor te) {
            cmd.setExecutor(te);
            cmd.setTabCompleter(te);
        }
    }

    @Override
    public void onDisable() {
        try {
            if (preview != null) preview.close();
            if (tasks != null) tasks.stop();
            if (webServer != null) {
                webServer.stop();
                webServer = null;
            }
            // 初始化失败不能再向未迁移的库写 last_seen。Bukkit 对象不跨线程。
            if (running) {
                long now = System.currentTimeMillis();
                taskProgress.flush();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    var id = p.getUniqueId();
                    var name = p.getName();
                    queue.submitTx(conn -> {
                        Ledger.touchAccount(conn, id, name, now);
                        return Result.success(null);
                    }).thenAccept(r -> {
                        if (!r.ok) getLogger().warning("[shutdown] 玩家最后在线时间写入失败");
                    });
                }
                // 等前一批进度事务返回，再重试已确认回滚的增量。
                Startup.require(queue.joinNow(conn -> Result.success(null)), "关闭队列同步");
                taskProgress.flush();
            }
        } catch (Exception e) {
            getLogger().severe("停服收尾异常：" + e);
        } finally {
            running = false;
            if (queue != null) queue.close();
            if (db != null) {
                try { db.close(); } catch (SQLException e) { getLogger().warning("db close: " + e); }
            }
        }
        getLogger().info("McAgora disabled");
    }

    /** /gadmin reload：重读 config.yml、messages.yml、shop.yml、special-items.yml、item-names.yml（数据库内数据不变）。 */
    public void reloadAll() {
        try {
            syncConfig("config.yml");
            var updated = PluginConfig.load(this);
            config.requireReloadable(updated);
            syncConfig("messages.yml");
            var texts = Messages.load(this);
            var shopCatalog = loadShopCatalog();
            var specialCatalog = loadSpecialCatalog();
            var names = loadItemNames();
            config = updated;
            messages = texts;
            this.shopCatalog = shopCatalog;
            this.specialCatalog = specialCatalog;
            itemNames = names;
        } catch (RuntimeException e) {
            getLogger().severe("[config] 重载失败，继续使用原运行配置：" + e);
            throw new IllegalStateException("配置重载失败，详见服务器日志", e);
        }
    }

    /**
     * 配置文件补写缺失键（D-037）：老版本用户的文件缺新键时，按 jar 内默认值补进文件，已有的键不动。
     * 文件不存在时先整份生成。解析或补写失败时中止本次启动/重载，避免意外选择其他数据库。
     */
    private void syncConfig(String fileName) {
        File file = RuntimeFiles.child(runtimeFolder, fileName).toFile();
        try (var in = getResource(fileName)) {
            if (in == null) throw new IllegalStateException("缺少内置资源");
            if (!file.exists()) {
                Files.copy(in, file.toPath());
                return;
            }
            RuntimeFiles.child(runtimeFolder, fileName + ".bak");
            RuntimeFiles.child(runtimeFolder, fileName + ".tmp");
            List<String> added = dev.mcagora.config.ConfigSync.mergeMissing(file,
                    new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if (!added.isEmpty()) {
                getLogger().info("[config] " + fileName + " 补写 " + added.size()
                        + " 个缺失配置项（已有配置未改动）");
            }
        } catch (Exception e) {
            throw new IllegalStateException("[config] " + fileName + " 无法读取或补齐，拒绝加载", e);
        }
    }

    /** 物品中文名对照表：数据目录 item-names.yml 优先，缺省从 jar 提取（D-036）。 */
    private dev.mcagora.market.ItemNames loadItemNames() {
        syncConfig("item-names.yml");
        dev.mcagora.market.ItemNames names =
                dev.mcagora.market.ItemNames.load(runtimeFolder.resolve("item-names.yml").toFile());
        getLogger().info("[web] 物品中文名对照表 " + names.size() + " 条");
        return names;
    }

    /** 商店目录加载：数据目录 shop.yml 优先，缺省从 jar 提取（§4.2）；缺失的新键先补写（D-037）。 */
    private ShopCatalog loadShopCatalog() {
        File file = runtimeFolder.resolve("shop.yml").toFile();
        syncConfig("shop.yml");
        YamlConfiguration yaml;
        try {
            yaml = YamlConfiguration.loadConfiguration(file);
            if (yaml.getConfigurationSection("categories") == null) {
                getLogger().warning("[shop] shop.yml categories 缺失，使用内置目录");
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
        File file = runtimeFolder.resolve("special-items.yml").toFile();
        syncConfig("special-items.yml");
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        if (yaml.getConfigurationSection("items") == null) {
            getLogger().warning("[special] special-items.yml items 缺失，使用内置目录");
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
    /** 领地世界 = 主世界（懒取；决策 D-039：不再创建独立领地世界）。 */
    public World landWorld() {
        return Bukkit.getWorld(config.land().worldName());
    }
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
