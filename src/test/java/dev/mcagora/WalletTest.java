package dev.mcagora;

import dev.mcagora.economy.Ledger;
import dev.mcagora.economy.Wallet;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static dev.mcagora.support.TestEnv.awaitOk;
import static org.junit.jupiter.api.Assertions.*;

class WalletTest {
    private static final UUID OWNER = TestEnv.uuid(1);

    private void verify(TestEnv env, long available, long frozen) throws Exception {
        assertEquals(new Wallet.Balance(available, frozen), awaitOk(env.ledger.wallet().balance(OWNER)).value);
        assertEquals(available, env.balanceOf(OWNER));
        assertEquals(available, env.queue.joinNow(c -> Result.success(Ledger.balanceOf(c, OWNER))).value);
    }

    @Test
    void freezeAndPartialReleaseCannotConsumeOtherHolds() throws Exception {
        try (var env = TestEnv.create()) {
            var w = env.ledger.wallet();
            assertEquals("wallet.no-account", w.balance(OWNER).get().code);
            env.seed(OWNER, "tester", 1);
            awaitOk(w.credit(OWNER, "income", 100, "TEST", 2));
            var first = w.freeze(OWNER, "f1", 60, "TEST", 3);
            var retry = w.freeze(OWNER, "f1", 60, "TEST", 4);
            assertEquals(awaitOk(first).value, awaitOk(retry).value);
            assertEquals("wallet.insufficient", w.debit(OWNER, "d", 41, "SHOP_BUY", 5).get().code);
            awaitOk(w.freeze(OWNER, "f2", 40, "TEST", 6));
            verify(env, 0, 100);
            awaitOk(w.release(OWNER, "r1", "f1", 35, 7));
            assertEquals("wallet.excess", w.release(OWNER, "over", "f1", 26, 8).get().code);
            assertEquals("wallet.conflict", w.release(OWNER, "r1", "f2", 35, 9).get().code);
            assertEquals("wallet.not-found", w.refund(OWNER, "wrong", "f1", 1, 10).get().code);
            awaitOk(w.release(OWNER, "r2", "f1", 25, 11));
            verify(env, 60, 40);
            awaitOk(w.release(OWNER, "r3", "f2", 40, 12));
            verify(env, 100, 0);
        }
    }

    @Test
    void restartRetainsReceiptLimitsAndReplayDoesNotPublishStaleBalance() throws Exception {
        var original = TestEnv.create();
        try (original) {
            original.seed(OWNER, "tester", 1);
            var w = original.ledger.wallet();
            awaitOk(w.credit(OWNER, "combat:mob", 500, "COMBAT", 2));
            awaitOk(w.debit(OWNER, "buy", 200, "SHOP_BUY", 3));
            awaitOk(w.refund(OWNER, "r1", "buy", 150, 4));
            awaitOk(w.freeze(OWNER, "freeze", 100, "TEST", 5));
            original.deleteOnClose = false;
        }
        try (var env = TestEnv.open(original.dbFile, original.rules)) {
            var w = env.ledger.wallet();
            verify(env, 350, 100);
            assertEquals(500L, awaitOk(w.credit(OWNER, "combat:mob", 500, "COMBAT", 7)).value.after().availableCents());
            verify(env, 350, 100);
            assertEquals("wallet.conflict", w.credit(OWNER, "combat:mob", 501, "COMBAT", 7).get().code);
            var partial = awaitOk(w.refund(OWNER, "r1", "buy", 150, 8)).value;
            assertEquals(4, partial.createdAt());
            assertEquals(partial, awaitOk(w.receipt(OWNER, "r1")).value);
            var other = TestEnv.uuid(2);
            env.seed(other, "other", 8);
            assertEquals("wallet.not-found", w.receipt(other, "r1").get().code);
            assertEquals("wallet.not-found", w.refund(other, "r2", "buy", 50, 8).get().code);
            assertEquals("wallet.excess", w.refund(OWNER, "r2", "buy", 51, 8).get().code);
            var a = w.refund(OWNER, "r2", "buy", 50, 9);
            var b = w.refund(OWNER, "r3", "buy", 50, 9);
            assertNotEquals(a.get(5, TimeUnit.SECONDS).ok, b.get(5, TimeUnit.SECONDS).ok);
            verify(env, 400, 100);
            assertEquals(5, awaitOk(w.history(OWNER, 10)).value.size());
            awaitOk(w.release(OWNER, "finish", "freeze", 100, 10));
            verify(env, 500, 0);
        }
    }

    @Test
    void failedAuditRollsBackBothBalancesAndReceipt() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(OWNER, "tester", 1);
            var w = env.ledger.wallet();
            awaitOk(w.credit(OWNER, "in", 100, "TEST", 2));
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) {
                    s.execute("""
                            CREATE TEMP TRIGGER fail_wallet BEFORE INSERT ON audit_log
                            WHEN NEW.action='WALLET_FREEZE'
                            BEGIN SELECT RAISE(ABORT,'M1: reject freeze'); END
                            """);
                }
                return Result.success(null);
            }).ok);
            assertEquals("error.internal", w.freeze(OWNER, "hold", 50, "TEST", 3).get().code);
            assertEquals("wallet.not-found", w.receipt(OWNER, "hold").get().code);
            verify(env, 100, 0);
            awaitOk(w.debit(OWNER, "buy", 10, "SHOP_BUY", 4));
            verify(env, 90, 0);
        }
    }

    @Test
    void totalIncludesFrozenAndNoImplicitFloatConversion() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(OWNER, "tester", 1);
            var w = env.ledger.wallet();
            assertEquals("wallet.invalid", w.credit(OWNER, "bad", -1, "TEST", 2).get().code);
            awaitOk(w.credit(OWNER, "max", Long.MAX_VALUE, "TEST", 2));
            awaitOk(w.freeze(OWNER, "hold", 10, "TEST", 3));
            assertEquals("wallet.overflow", w.credit(OWNER, "over", 1, "TEST", 4).get().code);
            assertFalse(env.queue.submitTx(c -> {
                Ledger.addBalance(c, OWNER, 1);
                return Result.success(null);
            }).get().ok);
            assertFalse(env.queue.submitTx(c -> {
                try (var s = c.createStatement()) {
                    s.execute("UPDATE players SET balance_cents=balance_cents+100");
                }
                return Result.success(null);
            }).get().ok);
            verify(env, Long.MAX_VALUE - 10, 10);
            awaitOk(w.release(OWNER, "finish", "hold", 10, 5));
            verify(env, Long.MAX_VALUE, 0);
        }
    }

    @Test
    void touchRepairsColdCacheAndHistoryIncludesFeesAndTaskIncome() throws Exception {
        try (var env = TestEnv.create()) {
            env.seed(OWNER, "tester", 1);
            var w = env.ledger.wallet();
            awaitOk(env.queue.submitTx(c -> Wallet.credit(c, OWNER, "sale", 95, "MARKET_SOLD", 2, 5)));
            env.cache.removeAccount(OWNER);
            env.seed(OWNER, "renamed", 3);
            verify(env, 95, 0);
            assertEquals("renamed", env.cache.account(OWNER).name());
            awaitOk(env.daily.checkin(OWNER, 4));
            var entries = awaitOk(w.history(OWNER, 5)).value;
            assertEquals(2, entries.size());
            assertEquals("CHECKIN", entries.getFirst().source());
            assertEquals(new Wallet.Entry(2, "MARKET_SOLD", 95, 5, "sale"), entries.getLast());
        }
    }
}
