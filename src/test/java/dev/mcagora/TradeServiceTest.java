package dev.mcagora;

import dev.mcagora.shop.ShopSellOps;
import dev.mcagora.shop.TradeActions;
import dev.mcagora.shop.TradeService;
import dev.mcagora.shop.TradeService.*;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.mcagora.support.TestEnv.awaitOk;
import static org.junit.jupiter.api.Assertions.*;

/** 真实队列和独立 SQLite，替身只代表主线程背包，不证明真实 Bukkit 序列化。 */
class TradeServiceTest {
    private static final UUID PLAYER = TestEnv.uuid(7);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T04:00:00Z"), TestEnv.ZONE);
    private static final Selection STACK = new Selection(2, 8, "iron;name=纪念;damage=3".getBytes(), "纪念");

    private static TradeService service(TestEnv env, Inventory port) {
        return new TradeService(env.queue, env.market, env.cache, port, CLOCK, () -> 36);
    }
    private static Order order(Kind kind) {
        var item = kind == Kind.BUY ? new Selection(-1, 1, "bread".getBytes(), "面包") : STACK;
        return new Order(PLAYER, UUID.randomUUID(), kind, item, 3, 125, true);
    }
    private static void rejectAudit(TestEnv env, String action) throws Exception {
        assertTrue(env.queue.joinNow(c -> {
            try (var st = c.createStatement()) {
                st.execute("CREATE TEMP TRIGGER reject_" + action + " BEFORE INSERT ON audit_log WHEN NEW.action='"
                        + action + "' BEGIN SELECT RAISE(ABORT,'M1: reject audit'); END");
            }
            return Result.success(null);
        }).ok);
    }

    @Test void buyOnceReplayAfterRestartAndRejectChangedIntent() throws Exception {
        var request = order(Kind.BUY);
        var env = TestEnv.create();
        long ref;
        try (env) {
            env.seed(PLAYER, "买家", 1);
            env.addFunds(PLAYER, 1000);
            var service = service(env, o -> { throw new AssertionError(); });
            var a = service.execute(request);
            var b = service.execute(request);
            var receipt = awaitOk(a).value;
            assertEquals(receipt, awaitOk(b).value);
            assertEquals(625, env.balanceOf(PLAYER));
            var rows = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(1, rows.size());
            assertEquals(3, rows.getFirst().quantity());
            ref = rows.getFirst().id();
            assertEquals(ref, receipt.reference());
            assertFalse(service.receipt(TestEnv.uuid(8), request.id()).get().ok);
            assertEquals("asset.conflict", service.execute(new Order(PLAYER, request.id(), Kind.BUY,
                    request.item(), 4, 125, false)).get().code);
            env.deleteOnClose = false;
        }
        try (var reopened = TestEnv.open(env.dbFile, env.rules)) {
            var service = service(reopened, o -> { throw new AssertionError(); });
            assertEquals(ref, awaitOk(service.execute(request)).value.reference());
            assertEquals(625, reopened.balanceOf(PLAYER));
            assertEquals(1, reopened.delivery.takeUndeliveredBatch(10).get().size());
        }
    }

    @Test void failedBuyAuditRollsBackDebitPendingAndCache() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(PLAYER, "买家", 1);
            env.addFunds(PLAYER, 1000);
            rejectAudit(env, "SHOP_BUY");
            var service = service(env, o -> { throw new AssertionError(); });
            var request = order(Kind.BUY);
            assertFalse(service.execute(request).get().ok);
            assertEquals(1000, env.balanceOf(PLAYER));
            assertEquals(1000, awaitOk(env.ledger.wallet().balance(PLAYER)).value.availableCents());
            assertFalse(service.receipt(PLAYER, request.id()).get().ok);
            assertTrue(env.delivery.takeUndeliveredBatch(10).get().isEmpty());
        }
    }

    @Test void lateSaleSettlesExactlyOnceAfterCallerTimeout() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(PLAYER, "卖家", 1);
            var gate = new CompletableFuture<Result<Void>>();
            var entered = new CountDownLatch(1);
            var calls = new AtomicInteger();
            var service = service(env, o -> { calls.incrementAndGet(); entered.countDown(); return gate; });
            var request = order(Kind.SELL);
            var client = service.execute(request);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> client.get(1, TimeUnit.MILLISECONDS));
            client.cancel(false);
            assertEquals(State.APPLYING, awaitOk(service.execute(request)).value.state());
            gate.complete(Result.success(null));
            var receipt = awaitOk(service.receipt(PLAYER, request.id())).value;
            assertEquals(State.DONE, receipt.state());
            assertEquals(3, receipt.removed());
            assertEquals(375, env.balanceOf(PLAYER));
            assertEquals(receipt, awaitOk(service.execute(request)).value);
            assertEquals(1, calls.get());
            assertEquals(375, env.balanceOf(PLAYER));
        }
    }

    @Test void changedSlotMetadataCountOfflineOrIllegalQuantityNeverSettle() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(PLAYER, "卖家", 1);
            for (var replacement : new Selection[]{new Selection(1, 8, STACK.bytes(), STACK.name()),
                    new Selection(2, 7, STACK.bytes(), STACK.name()),
                    new Selection(2, 8, "iron;name=纪念;damage=4".getBytes(), STACK.name()), null}) {
                if (replacement != null) assertNotEquals(ShopSellOps.version(STACK), ShopSellOps.version(replacement));
                var service = service(env, o -> CompletableFuture.completedFuture(o.item().matches(replacement)
                        ? Result.success(null) : Result.fail(replacement == null ? "asset.offline" : "asset.changed")));
                var result = awaitOk(service.execute(order(Kind.LIST)));
                assertEquals(State.REJECTED, result.value.state());
                assertEquals(replacement == null ? "asset.offline" : "asset.changed", TradeActions.outcome(result).code);
            }
            var service = service(env, o -> { throw new AssertionError(); });
            for (int qty : new int[]{-1, 0, 9, 513}) {
                assertFalse(service.execute(new Order(PLAYER, UUID.randomUUID(), Kind.SELL, STACK, qty, 1, true)).get().ok);
            }
            assertFalse(service.execute(new Order(PLAYER, UUID.randomUUID(), Kind.LIST, STACK, 2, Long.MAX_VALUE, true)).get().ok);
            assertEquals(0, env.balanceOf(PLAYER));
            assertTrue(env.market.activeListings().isEmpty());
            assertTrue(env.delivery.mailOf(PLAYER).get().isEmpty());
        }
    }

    @Test void saleOrListingFailureReturnsOnlyConfirmedQuantityWithOriginalBytes() throws Exception {
        for (Kind kind : new Kind[]{Kind.SELL, Kind.LIST}) try (var env = TestEnv.create()) {
            env.seed(PLAYER, "卖家", 1);
            rejectAudit(env, "TRADE_DONE");
            var service = service(env, o -> CompletableFuture.completedFuture(Result.success(null)));
            var order = order(kind);
            assertEquals(State.RETURNED, awaitOk(service.execute(order)).value.state());
            assertEquals(State.RETURNED, awaitOk(service.execute(order)).value.state());
            var mail = env.delivery.mailOf(PLAYER).get();
            assertEquals(1, mail.size());
            assertEquals(3, mail.getFirst().quantity());
            assertArrayEquals(STACK.bytes(), mail.getFirst().itemBytes());
            assertEquals(0, env.balanceOf(PLAYER));
            assertEquals(0, awaitOk(env.ledger.wallet().balance(PLAYER)).value.availableCents());
            assertTrue(env.market.activeListings().isEmpty());
        }
    }

    @Test void successfulListingPublishedOnceAndUnknownInventoryNeverAutoReturns() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(PLAYER, "卖家", 1);
            var request = order(Kind.LIST);
            var service = service(env, o -> CompletableFuture.completedFuture(Result.success(null)));
            var done = awaitOk(service.execute(request)).value;
            assertEquals(done, awaitOk(service.execute(request)).value);
            assertEquals(1, env.market.activeListings().size());
            var listing = env.market.activeListings().getFirst();
            assertEquals(done.reference(), listing.id());
            assertArrayEquals(STACK.bytes(), listing.itemBytes());
            assertEquals(3, listing.quantity());
            var failed = service(env, o -> CompletableFuture.failedFuture(new IllegalStateException("unknown")));
            var receipt = awaitOk(failed.execute(order(Kind.SELL))).value;
            assertEquals(State.REVIEW, receipt.state());
            assertNull(receipt.removed());
            assertTrue(env.delivery.mailOf(PLAYER).get().isEmpty());
            assertEquals(0, env.balanceOf(PLAYER));
        }
    }

    @Test void failedCompensationKeepsConfirmedRemovalForReviewNotAutomaticRetry() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(PLAYER, "卖家", 1);
            rejectAudit(env, "TRADE_DONE");
            rejectAudit(env, "TRADE_DESTINATION");
            var service = service(env, o -> CompletableFuture.completedFuture(Result.success(null)));
            var request = order(Kind.LIST);
            var receipt = awaitOk(service.execute(request)).value;
            assertEquals(State.REVIEW, receipt.state());
            assertEquals(3, receipt.removed());
            assertTrue(env.delivery.mailOf(PLAYER).get().isEmpty());
            assertTrue(env.market.activeListings().isEmpty());
            assertEquals(receipt, awaitOk(service.execute(request)).value);
            assertFalse(service.resolve(PLAYER, request.id(), 0, "tester", "数量不一致").get().ok);
            assertTrue(env.queue.joinNow(c -> {
                try (var st = c.createStatement()) { st.execute("DROP TRIGGER reject_TRADE_DESTINATION"); }
                return Result.success(null);
            }).ok);
            assertEquals(State.RETURNED, awaitOk(service.resolve(PLAYER, request.id(), 3, "tester", "确认")).value.state());
            assertEquals(3, env.delivery.mailOf(PLAYER).get().getFirst().quantity());
        }
    }

    @Test void restartQuarantinesUnfinishedInventoryAndResolutionRequiresEvidenceOnce() throws Exception {
        var env = TestEnv.create();
        var request = order(Kind.LIST);
        try (env) {
            env.seed(PLAYER, "卖家", 1);
            var service = service(env, o -> new CompletableFuture<>());
            service.execute(request);
            assertEquals(State.APPLYING, awaitOk(service.receipt(PLAYER, request.id())).value.state());
            env.deleteOnClose = false;
        }
        try (var reopened = TestEnv.open(env.dbFile, env.rules)) {
            var service = service(reopened, o -> { throw new AssertionError(); });
            assertEquals(1, awaitOk(service.recover()).value);
            assertEquals(0, awaitOk(service.recover()).value);
            assertEquals(State.REVIEW, awaitOk(service.execute(request)).value.state());
            assertTrue(reopened.market.activeListings().isEmpty());
            assertTrue(reopened.delivery.mailOf(PLAYER).get().isEmpty());
            assertFalse(service.resolve(PLAYER, request.id(), 2, "tester", "").get().ok);
            assertFalse(service.resolve(PLAYER, request.id(), 4, "tester", "test").get().ok);
            assertEquals(State.RETURNED, awaitOk(service.resolve(PLAYER, request.id(), 2, "tester", "核对存档")).value.state());
            assertFalse(service.resolve(PLAYER, request.id(), 2, "tester", "重复").get().ok);
            var mail = reopened.delivery.mailOf(PLAYER).get();
            assertEquals(1, mail.size());
            assertEquals(2, mail.getFirst().quantity());
            assertArrayEquals(STACK.bytes(), mail.getFirst().itemBytes());
        }
    }
}
