package dev.mcagora;

import dev.mcagora.economy.Ledger;
import dev.mcagora.market.MarketService;
import dev.mcagora.special.SpecialCatalog;
import dev.mcagora.special.SpecialItemService;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static dev.mcagora.support.TestEnv.awaitOk;
import static org.junit.jupiter.api.Assertions.*;

class MarketReliabilityTest {
    private static final UUID SELLER = TestEnv.uuid(1), BUYER = TestEnv.uuid(2);
    private static final byte[] ITEM = {1, 7, 9};
    private static final long NOW = TestEnv.millis("2026-12-20T12:00");

    private static void sql(TestEnv env, String... statements) throws Exception {
        assertTrue(env.queue.joinNow(c -> {
            try (var s = c.createStatement()) {
                for (var query : statements) s.execute(query);
            }
            return Result.success(null);
        }).ok);
    }

    private static long count(TestEnv env, String query) throws Exception {
        return awaitOk(env.queue.submit(c -> {
            try (var s = c.createStatement(); var r = s.executeQuery("SELECT COUNT(*) FROM " + query)) {
                if (!r.next()) throw new AssertionError("查询未返回行数");
                return Result.success(r.getLong(1));
            }
        })).value;
    }

    @Test
    void failedExpiryBatchKeepsEntireActiveIndex() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(SELLER, "seller", NOW);
            for (int i = 0; i < 2; i++) awaitOk(env.market.list(SELLER, ITEM, "矿石", 1, 20, NOW));
            sql(env, """
                    CREATE TEMP TRIGGER fail_second BEFORE INSERT ON pending_deliveries
                    WHEN EXISTS(SELECT 1 FROM pending_deliveries)
                    BEGIN SELECT RAISE(ABORT, 'M1 reject second return'); END
                    """);
            long later = NOW + TimeUnit.DAYS.toMillis(3);
            var failed = env.market.sweepExpired(later);
            failed.handle((r, t) -> null).get(5, TimeUnit.SECONDS);
            assertEquals(2, count(env, "market_listings WHERE status='ACTIVE'"));
            assertEquals(0, count(env, "pending_deliveries"));
            assertEquals(2, env.market.activeListings().size());
            assertTrue(failed.isCompletedExceptionally());
            sql(env, "DROP TRIGGER fail_second");
            assertEquals(2, env.market.sweepExpired(later).get(5, TimeUnit.SECONDS));
            assertTrue(env.market.activeListings().isEmpty());
            assertEquals(2, count(env, "pending_deliveries"));
        }
    }

    @Test
    void failureAtCommitDoesNotPublishSaleOrLeakPatchesIntoNextJob() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(SELLER, "seller", NOW);
            env.seed(BUYER, "buyer", NOW);
            env.addFunds(BUYER, 120);
            long listing = awaitOk(env.market.list(SELLER, ITEM, "矿石", 2, 40, NOW)).value.listingId();
            // 任务与补丁均已准备，但 SQLite 在 COMMIT 才发现延迟约束失败。
            sql(env, "CREATE TEMP TABLE parent(id INTEGER PRIMARY KEY)",
                    "CREATE TEMP TABLE child(p INTEGER REFERENCES parent(id) DEFERRABLE INITIALLY DEFERRED)",
                    "CREATE TEMP TRIGGER fail_commit AFTER INSERT ON pending_deliveries "
                            + "BEGIN INSERT INTO child VALUES(1); END");
            assertFalse(env.market.buy(BUYER, listing, NOW).get(5, TimeUnit.SECONDS).ok);
            assertEquals(1, count(env, "market_listings WHERE status='ACTIVE'"));
            assertEquals(0, count(env, "pending_deliveries"));
            assertEquals(0, count(env, "market_receipts"));
            assertEquals(0, count(env, "wallet_ops"));
            assertEquals(1, env.market.activeListings().size());
            awaitOk(env.market.list(SELLER, ITEM, "矿石", 1, 20, NOW));
            assertEquals(120, env.balanceOf(BUYER));
            assertEquals(0, env.balanceOf(SELLER));
            assertEquals(120, awaitOk(env.queue.submit(c -> Result.success(Ledger.balanceOf(c, BUYER)))).value);
        }
    }

    @Test
    void overflowingGuildPoolCannotConvertToRealOrChargeBuyer() throws Exception {
        try (var env = TestEnv.create()) {
            var leader = TestEnv.uuid(3);
            env.seed(SELLER, "seller", NOW);
            env.seed(BUYER, "buyer", NOW);
            env.seed(leader, "leader", NOW);
            env.addFunds(BUYER, 1000);
            var guild = awaitOk(env.guilds.create("admin", "商会", "MC", leader, NOW)).value;
            awaitOk(env.guilds.invite(guild.id(), leader, SELLER, NOW));
            awaitOk(env.guilds.accept(SELLER, guild.id(), NOW));
            sql(env, "UPDATE guilds SET fund_cents=9223372036854775807 WHERE id=" + guild.id());
            env.guilds.loadCacheNow();
            long listing = awaitOk(env.market.list(SELLER, ITEM, "矿石", 2, 100, NOW)).value.listingId();
            assertFalse(env.market.buy(BUYER, listing, NOW).get(5, TimeUnit.SECONDS).ok);
            assertEquals(1000, env.balanceOf(BUYER));
            assertEquals(0, env.balanceOf(SELLER));
            assertEquals(1, count(env, "guilds WHERE typeof(fund_cents)='integer' AND fund_cents=9223372036854775807"));
            assertEquals(Long.MAX_VALUE, env.cache.guild(guild.id()).fundCents());
            assertEquals(0, count(env, "pending_deliveries"));
            assertEquals(0, count(env, "wallet_ops WHERE source IN ('MARKET_BUY','MARKET_SOLD')"));
            assertEquals(1, env.market.activeListings().size());
        }
    }

    @Test
    void failedReloadIsVisibleAndDoesNotPublishPartialIndex() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(SELLER, "seller", NOW);
            var listed = awaitOk(env.market.list(SELLER, ITEM, "矿石", 2, 100, NOW)).value;
            sql(env, "CREATE TEMP TABLE market_listings(id INTEGER)");
            var failure = assertThrows(IllegalStateException.class, env.market::loadCacheNow);
            assertTrue(failure.getMessage().contains("市场缓存加载失败"));
            assertEquals(listed.listingId(), env.market.activeListings().getFirst().id());
        }
    }

    @Test
    void onlyPartiesCanReadDurableReceiptAndRetryCannotBuyAgain() throws Exception {
        var first = TestEnv.create();
        MarketService.Receipt receipt;
        try (first) {
            first.seed(SELLER, "seller", NOW);
            first.seed(BUYER, "buyer", NOW);
            first.addFunds(BUYER, 120);
            long id = awaitOk(first.market.list(SELLER, ITEM, "矿石", 2, 40, NOW)).value.listingId();
            var sale = awaitOk(first.market.buy(BUYER, id, NOW)).value;
            receipt = awaitOk(first.market.receipt(BUYER, id)).value;
            assertEquals(receipt, awaitOk(first.market.receipt(SELLER, id)).value);
            assertEquals("SOLD", receipt.status());
            assertEquals(80, receipt.paidCents());
            assertEquals(76, receipt.sellerNetCents());
            assertEquals(4, receipt.baseTaxCents());
            assertEquals(0, receipt.guildFeeCents());
            assertEquals(receipt.pendingId(), sale.pendingId());
            assertEquals(1, count(first, "pending_deliveries WHERE quantity=2 AND id=" + sale.pendingId()));
            assertEquals(1, count(first, "wallet_ops WHERE kind='CREDIT' AND fee_cents=4 AND amount_cents=76"));
            assertEquals("market.receipt-missing", first.market.receipt(TestEnv.uuid(3), id).get(5, TimeUnit.SECONDS).code);
            first.deleteOnClose = false;
        }
        try (var next = TestEnv.open(first.dbFile, first.rules)) {
            assertEquals(receipt, awaitOk(next.market.receipt(BUYER, receipt.listingId())).value);
            assertEquals("market.not-active", next.market.buy(BUYER, receipt.listingId(), NOW).get(5, TimeUnit.SECONDS).code);
            assertEquals(1, count(next, "pending_deliveries"));
            assertEquals(2, count(next, "wallet_ops WHERE source IN ('MARKET_BUY','MARKET_SOLD')"));
            assertTrue(next.market.activeListings().isEmpty());
        }
    }

    @Test
    void overflowAndCallerRollbackDoNotExposeListing() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(SELLER, "seller", NOW);
            assertEquals("market.invalid-input", env.market.list(SELLER, ITEM, "矿石", 3, Long.MAX_VALUE, NOW)
                    .get(5, TimeUnit.SECONDS).code);
            var rolledBack = env.queue.submitTx(c -> {
                var listing = env.market.listInTx(c, SELLER, ITEM, "矿石", 2, 15, NOW);
                if (!listing.ok) return listing;
                return Result.fail("test.caller-aborted");
            }).get(5, TimeUnit.SECONDS);
            assertEquals("test.caller-aborted", rolledBack.code);
            assertTrue(env.market.activeListings().isEmpty());
            assertEquals(0, count(env, "market_listings"));
            assertEquals(0, count(env, "audit_log WHERE action='MARKET_LIST'"));
            var listed = awaitOk(env.market.list(SELLER, ITEM, "矿石", 2, 15, NOW)).value;
            awaitOk(env.market.cancel(SELLER, listed.listingId(), NOW));
            var receipt = awaitOk(env.market.receipt(SELLER, listed.listingId())).value;
            assertEquals("CANCELLED", receipt.status());
            assertEquals(0, receipt.paidCents());
            assertEquals(1, count(env, "pending_deliveries WHERE quantity=2 AND id=" + receipt.pendingId()));
            assertFalse(env.market.cancel(SELLER, listed.listingId(), NOW).get(5, TimeUnit.SECONDS).ok);
            assertEquals(1, count(env, "pending_deliveries"));
        }
    }

    private static SpecialItemService special(TestEnv env) throws Exception {
        var yaml = new YamlConfiguration();
        yaml.loadFromString("""
                items:
                  last:
                    name: 最后一件
                    material: DRAGON_EGG
                    price: 1.00
                    limited: 1
                """);
        var catalog = new SpecialCatalog(yaml);
        return new SpecialItemService(env.db, env.queue, () -> catalog, null, env.cache);
    }

    @Test
    void ordinaryAndSpecialOrdersShareOnePlayerScopedId() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(BUYER, "buyer", NOW);
            env.addFunds(BUYER, 500);
            var trades = new dev.mcagora.shop.TradeService(env.queue, env.market, env.cache,
                    order -> { throw new AssertionError(); }, java.time.Clock.systemUTC(), () -> 36);
            var special = special(env);
            var template = new dev.mcagora.shop.TradeService.Selection(-1, 1, ITEM, "普通");
            for (boolean specialFirst : new boolean[]{false, true}) {
                UUID id = UUID.randomUUID();
                var order = new dev.mcagora.shop.TradeService.Order(BUYER, id,
                        dev.mcagora.shop.TradeService.Kind.BUY, template, 1, 100, false);
                long ref;
                if (specialFirst) {
                    ref = awaitOk(special.buyEncoded(BUYER, "last", 1, ITEM, "最后一件", NOW, id.toString())).value.pendingId();
                    assertFalse(trades.execute(order).get().ok);
                } else {
                    ref = awaitOk(trades.execute(order)).value.reference();
                    assertFalse(special.buyEncoded(BUYER, "last", 1, ITEM, "最后一件", NOW, id.toString()).get().ok);
                }
                assertEquals(ref, awaitOk(trades.receipt(BUYER, id)).value.reference());
                assertFalse(trades.receipt(SELLER, id).get().ok);
            }
            assertEquals(300, env.balanceOf(BUYER));
            assertEquals(2, count(env, "pending_deliveries"));
            assertEquals(2, count(env, "wallet_ops"));
        }
    }

    @Test
    void simultaneousLastItemAndReplayAcrossRestart() throws Exception {
        var first = TestEnv.create();
        UUID winner;
        SpecialItemService.BuyResult bought;
        try (first; var executor = Executors.newFixedThreadPool(2)) {
            var service = special(first);
            first.seed(SELLER, "one", NOW);
            first.seed(BUYER, "two", NOW);
            first.addFunds(SELLER, 500);
            first.addFunds(BUYER, 500);
            var start = new CyclicBarrier(2);
            var a = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.buyEncoded(SELLER, "last", 1, ITEM, "最后一件", NOW, "buy").get(5, TimeUnit.SECONDS);
            });
            var b = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.buyEncoded(BUYER, "last", 1, ITEM, "最后一件", NOW, "buy").get(5, TimeUnit.SECONDS);
            });
            var one = a.get(10, TimeUnit.SECONDS);
            var two = b.get(10, TimeUnit.SECONDS);
            assertNotEquals(one.ok, two.ok);
            assertEquals("special.sold-out", one.ok ? two.code : one.code);
            winner = one.ok ? SELLER : BUYER;
            bought = one.ok ? one.value : two.value;
            assertEquals(400, first.balanceOf(winner));
            assertEquals(500, first.balanceOf(one.ok ? BUYER : SELLER));
            assertEquals(1, count(first, "pending_deliveries WHERE quantity=1 AND id=" + bought.pendingId()));
            assertFalse(service.receipt(one.ok ? BUYER : SELLER, "buy").get(5, TimeUnit.SECONDS).ok);
            first.deleteOnClose = false;
        }
        try (var next = TestEnv.open(first.dbFile, first.rules)) {
            var service = special(next);
            assertEquals(bought, awaitOk(service.receipt(winner, "buy")).value);
            assertEquals(bought, awaitOk(service.buyEncoded(winner, "last", 1, ITEM, "最后一件", NOW + 1, "buy")).value);
            assertEquals("market.operation-conflict", service.buyEncoded(winner, "last", 2, ITEM, "最后一件", NOW, "buy")
                    .get(5, TimeUnit.SECONDS).code);
            assertEquals(1, count(next, "pending_deliveries"));
            assertEquals(1, count(next, "wallet_ops WHERE source='SPECIAL_BUY'"));
            assertEquals(1, count(next, "special_stock WHERE sold=1"));
            assertEquals(1, count(next, "audit_log WHERE action='SPECIAL_BUY'"));
            assertEquals(400, next.balanceOf(winner));
        }
    }

    @Test
    void rejectedSpecialAuditRollsBackStockWalletAndDelivery() throws Exception {
        try (var env = TestEnv.create()) {
            var service = special(env);
            env.seed(BUYER, "buyer", NOW);
            env.addFunds(BUYER, 120);
            sql(env, """
                    CREATE TEMP TRIGGER fail_audit BEFORE INSERT ON audit_log WHEN NEW.action='SPECIAL_BUY'
                    BEGIN SELECT RAISE(ABORT, 'M1 reject special audit'); END
                    """);
            assertFalse(service.buyEncoded(BUYER, "last", 1, ITEM, "最后一件", NOW, "audit")
                    .get(5, TimeUnit.SECONDS).ok);
            assertEquals(1, service.remainingAsync("last").get(5, TimeUnit.SECONDS));
            assertEquals(120, env.balanceOf(BUYER));
            assertEquals(0, count(env, "wallet_ops"));
            assertEquals(0, count(env, "special_receipts"));
            assertEquals(0, count(env, "pending_deliveries"));
            sql(env, "DROP TRIGGER fail_audit");
            awaitOk(service.buyEncoded(BUYER, "last", 1, ITEM, "最后一件", NOW, "audit"));
            assertEquals(20, env.balanceOf(BUYER));
        }
    }
}
