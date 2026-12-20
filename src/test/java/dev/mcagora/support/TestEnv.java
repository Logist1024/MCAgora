package dev.mcagora.support;

import dev.mcagora.cache.DataCache;
import dev.mcagora.db.Database;
import dev.mcagora.db.Schema;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.guild.GuildRules;
import dev.mcagora.guild.GuildService;
import dev.mcagora.land.LandRules;
import dev.mcagora.land.LandService;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.market.MarketRules;
import dev.mcagora.market.MarketService;
import dev.mcagora.market.RealFundPool;
import dev.mcagora.task.DailyService;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** 测试环境：临时 SQLite + 真实串行队列，服务与生产同构（无 Bukkit 依赖）。 */
public final class TestEnv implements AutoCloseable {

    public static final Logger LOG = Logger.getLogger("mcagora-test");
    /** 测试固定时区（与生产默认一致）。 */
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public final Path dbFile;
    public final Database db;
    public final WriteQueue queue;
    public final DataCache cache;
    public final Ledger ledger;
    public final GuildService guilds;
    public final GuildRules rules;
    public final LandRules landRules;
    public final LandService land;
    public final MarketRules marketRules;
    public final DeliveryService delivery;
    public final MarketService market;
    public final TaskService tasks;
    public final DailyService daily;

    private TestEnv(Path dbFile, Database db, WriteQueue queue, DataCache cache,
                    Ledger ledger, GuildService guilds, GuildRules rules,
                    LandRules landRules, LandService land,
                    MarketRules marketRules, DeliveryService delivery,
                    MarketService market, TaskService tasks, DailyService daily) {
        this.dbFile = dbFile;
        this.db = db;
        this.queue = queue;
        this.cache = cache;
        this.ledger = ledger;
        this.guilds = guilds;
        this.rules = rules;
        this.landRules = landRules;
        this.land = land;
        this.marketRules = marketRules;
        this.delivery = delivery;
        this.market = market;
        this.tasks = tasks;
        this.daily = daily;
    }

    public static TestEnv create() throws Exception {
        return create(new GuildRules(2, 12, 2, 5, 30, 5,
                5 * 60_000L, true, 24 * 3_600_000L, 30, 7,
                new BigDecimal("0.002"), new BigDecimal("0.005")));
    }

    public static TestEnv create(GuildRules rules) throws Exception {
        Path file = Files.createTempFile("mcagora-test-", ".db");
        Files.deleteIfExists(file);
        return open(file, rules);
    }

    /** 复用既有库文件打开（重启/升级模拟：库文件保留，连接与队列重建）。 */
    public static TestEnv open(Path file, GuildRules rules) throws Exception {
        Database db = Database.open(file, 1);
        WriteQueue queue = new WriteQueue(db, LOG);
        Schema.migrate(db, 0);
        DataCache cache = new DataCache();
        Ledger ledger = new Ledger(db, queue, cache, LOG);
        GuildService guilds = new GuildService(db, queue, cache, () -> rules);
        guilds.loadCacheNow();
        LandRules landRules = LandRules.defaults();
        LandService land = new LandService(db, queue, () -> landRules, () -> ZONE,
                cache::putGuild);
        land.loadCacheNow();
        MarketRules marketRules = MarketRules.defaults();
        DeliveryService delivery = new DeliveryService(db, queue, () -> marketRules);
        RealFundPool fundPool = new RealFundPool();
        MarketService market = new MarketService(db, queue, cache, () -> marketRules,
                fundPool, (conn, buyer, seller, now) ->
                        TaskService.progressTrade(conn, buyer, seller, now, marketRules, ZONE));
        market.loadCacheNow();
        TaskService tasks = new TaskService(db, queue, () -> marketRules, () -> ZONE, cache);
        DailyService daily = new DailyService(db, queue, () -> marketRules, () -> ZONE, cache);
        return new TestEnv(file, db, queue, cache, ledger, guilds, rules, landRules, land,
                marketRules, delivery, market, tasks, daily);
    }

    /** 等待队列任务完成并返回 Result（失败即抛出，避免测试静默通过）。 */
    public static <T> Result<T> awaitOk(CompletableFuture<Result<T>> future) throws Exception {
        Result<T> r = future.get(15, TimeUnit.SECONDS);
        if (!r.ok) throw new AssertionError("job failed: " + r);
        return r;
    }

    /** 建/刷新账户并等待完成。 */
    public void seed(UUID uuid, String name, long now) throws Exception {
        awaitOk(ledger.touch(uuid, name, now));
    }

    /** 直接加余额（测试预置资金，不经命令层）；cents=0 时只刷新缓存（账户须已 seed）。 */
    public void addFunds(UUID uuid, long cents) throws Exception {
        if (cents > 0) {
            queue.joinNow(conn -> {
                dev.mcagora.economy.Ledger.addBalance(conn, uuid, cents);
                return Result.success(null);
            });
        }
        var acc = cache.account(uuid);
        cache.putAccount(new dev.mcagora.cache.Views.AccountView(
                uuid, acc == null ? "?" : acc.name(),
                (acc == null ? 0 : acc.balanceCents()) + cents,
                acc == null ? 0 : acc.lastSeen()));
    }

    public long balanceOf(UUID uuid) {
        var acc = cache.account(uuid);
        return acc == null ? 0L : acc.balanceCents();
    }

    public static UUID uuid(int n) {
        return new UUID(0, n);
    }

    public static String u(int n) {
        return Ids.fmt(uuid(n));
    }

    /** 生态时区下的时刻："2026-12-20T00:05" → epoch millis（领地日结/任务测试用）。 */
    public static long millis(String isoDateTime) {
        return java.time.LocalDateTime.parse(isoDateTime).atZone(ZONE).toInstant().toEpochMilli();
    }

    /** 生态时区下的日期键。 */
    public static String day(long millis) {
        return dev.mcagora.util.DayKey.of(millis, ZONE);
    }

    /** 置 false 可保留库文件（重启/升级模拟），由测试自行清理。 */
    public boolean deleteOnClose = true;

    @Override
    public void close() throws Exception {
        queue.close();
        db.close();
        if (!deleteOnClose) return;
        Files.deleteIfExists(dbFile);
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-wal"));
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-shm"));
    }
}
