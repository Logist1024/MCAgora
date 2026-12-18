package dev.mcagora.support;

import dev.mcagora.cache.DataCache;
import dev.mcagora.db.Database;
import dev.mcagora.db.Schema;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.guild.GuildRules;
import dev.mcagora.guild.GuildService;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** 测试环境：临时 SQLite + 真实串行队列，服务与生产同构（无 Bukkit 依赖）。 */
public final class TestEnv implements AutoCloseable {

    public static final Logger LOG = Logger.getLogger("mcagora-test");

    public final Path dbFile;
    public final Database db;
    public final WriteQueue queue;
    public final DataCache cache;
    public final Ledger ledger;
    public final GuildService guilds;
    public final GuildRules rules;

    private TestEnv(Path dbFile, Database db, WriteQueue queue, DataCache cache,
                    Ledger ledger, GuildService guilds, GuildRules rules) {
        this.dbFile = dbFile;
        this.db = db;
        this.queue = queue;
        this.cache = cache;
        this.ledger = ledger;
        this.guilds = guilds;
        this.rules = rules;
    }

    public static TestEnv create() throws Exception {
        return create(new GuildRules(2, 12, 2, 5, 30, 5,
                5 * 60_000L, true, 24 * 3_600_000L, 30, 7,
                new BigDecimal("0.002"), new BigDecimal("0.005")));
    }

    public static TestEnv create(GuildRules rules) throws Exception {
        Path file = Files.createTempFile("mcagora-test-", ".db");
        Files.deleteIfExists(file);
        Database db = Database.open(file, 1);
        WriteQueue queue = new WriteQueue(db, LOG);
        Schema.migrate(db, 0);
        DataCache cache = new DataCache();
        Ledger ledger = new Ledger(db, queue, cache, LOG);
        GuildService guilds = new GuildService(db, queue, cache, () -> rules);
        guilds.loadCacheNow();
        return new TestEnv(file, db, queue, cache, ledger, guilds, rules);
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

    /** 直接加余额（测试预置资金，不经命令层）。 */
    public void addFunds(UUID uuid, long cents) throws Exception {
        queue.joinNow(conn -> {
            dev.mcagora.economy.Ledger.addBalance(conn, uuid, cents);
            return Result.success(null);
        });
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

    @Override
    public void close() throws Exception {
        queue.close();
        db.close();
        Files.deleteIfExists(dbFile);
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-wal"));
        Files.deleteIfExists(dbFile.resolveSibling(dbFile.getFileName() + "-shm"));
    }
}
