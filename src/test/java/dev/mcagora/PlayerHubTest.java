package dev.mcagora;

import dev.mcagora.application.MenuState;
import dev.mcagora.application.PlayerHub;
import dev.mcagora.application.PlayerHub.Action;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;

import static dev.mcagora.support.TestEnv.awaitOk;
import static dev.mcagora.support.TestEnv.uuid;
import static org.junit.jupiter.api.Assertions.*;

class PlayerHubTest {
    private static final long NOW = TestEnv.millis("2026-12-20T23:59");
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(NOW), TestEnv.ZONE);

    private static PlayerHub.Option option(PlayerHub.Summary s, Action action) {
        return s.actions().stream().filter(o -> o.action() == action).findFirst().orElseThrow();
    }

    @Test void actionPermissionsAreIndependentAndRecheckedAtExecution() {
        var owner = uuid(1);
        var granted = new java.util.HashSet<>(Set.of("mcagora.shop"));
        assertTrue(PlayerHub.authorize(Action.SHOP_SELL, owner, owner, true, granted::contains).ok);
        for (var action : Set.of(Action.MARKET_BUY, Action.MARKET_LIST, Action.MAIL_CLAIM)) {
            assertEquals("error.no-permission", PlayerHub.authorize(action, owner, owner, true, granted::contains).code);
        }
        granted.clear();
        assertFalse(PlayerHub.authorize(Action.SHOP_SELL, owner, owner, true, granted::contains).ok);
        assertEquals("asset.offline", PlayerHub.authorize(Action.SHOP_BUY, owner, owner, false, n -> true).code);
    }

    @Test void ownSnapshotRespectsModulesAndOnlineState() throws Exception {
        try (var env = TestEnv.create()) {
            var hub = new PlayerHub(env.queue, CLOCK);
            var owner = uuid(1);
            assertEquals("error.no-permission", hub.summary(uuid(2), owner, true).get().code);
            assertEquals("wallet.no-account", hub.summary(owner, owner, true).get().code);
            env.seed(owner, "甲", NOW);
            env.seed(uuid(2), "乙", NOW);
            var guild = awaitOk(env.guilds.create("admin", "公会甲", "AA", uuid(2), NOW)).value;
            awaitOk(env.guilds.invite(guild.id(), uuid(2), owner, NOW));
            var empty = awaitOk(hub.summary(owner, owner, true)).value;
            assertEquals("mail.empty", option(empty, Action.MAIL_CLAIM).reasonCode());
            assertEquals(1, empty.inviteCount());
            awaitOk(env.ledger.wallet().credit(owner, "credit", 600, "TEST", NOW));
            awaitOk(env.ledger.wallet().freeze(owner, "hold", 99, "TEST", NOW));
            awaitOk(env.queue.submitTx(c -> {
                DeliveryService.mailInsert(c, owner, new byte[]{1}, "一件", 1, "TEST", NOW);
                DeliveryService.escrowInsert(c, owner, new byte[]{2}, "两件", 2, "TEST", NOW);
                return Result.success(null);
            }));
            var s = awaitOk(hub.summary(owner, owner, true)).value;
            assertEquals(501, s.availableCents());
            assertEquals(99, s.frozenCents());
            assertEquals("wallet.overflow", s.quote(Action.SHOP_SELL, "面包", 1, Long.MAX_VALUE - 501, 0).code);
            assertEquals(1, s.mailCount());
            assertTrue(option(s, Action.MAIL_CLAIM).enabled());
            assertEquals("market.escrow-block", option(s, Action.MARKET_LIST).reasonCode());
            assertEquals("2026-12-20 23:59:00", hub.formatTime(s.asOf()));
            var later = new PlayerHub(env.queue, Clock.fixed(CLOCK.instant().plusSeconds(301), TestEnv.ZONE));
            var offline = awaitOk(later.summary(owner, owner, false)).value;
            assertEquals(0, offline.inviteCount());
            assertTrue(option(offline, Action.MAIL).enabled());
            assertEquals("asset.offline", option(offline, Action.MAIL_CLAIM).reasonCode());
            assertFalse(PlayerHub.authorize(Action.SHOP_SELL, uuid(2), owner, true).ok);
            assertFalse(PlayerHub.authorize(Action.SHOP_SELL, owner, owner, false).ok);
            var limited = awaitOk(hub.summary(owner, owner, true, Set.of(Action.WALLET, Action.MAIL_CLAIM))).value;
            assertNull(limited.inviteCount());
            assertNull(limited.mailCount());
            assertEquals(1, limited.actions().size());
            assertFalse(hub.summary(owner, owner, true, Set.of(Action.MAIL)).get().ok);
        }
    }

    @Test void shopPreviewChecksAmountsAndNeverChangesWallet() throws Exception {
        try (var env = TestEnv.create()) {
            var hub = new PlayerHub(env.queue, CLOCK);
            var owner = uuid(1);
            env.seed(owner, "甲", NOW);
            env.addFunds(owner, 1_000);
            var s = awaitOk(hub.summary(owner, owner, true)).value;
            var rich = s.quote(Action.SHOP_BUY, "面包", 3, 300, 20).value;
            assertEquals(920, rich.amountCents());
            assertEquals(80L, rich.afterCents());
            assertEquals(0, rich.shortfallCents());
            var poor = s.quote(Action.SHOP_BUY, "面包", 4, 300, 20).value;
            assertEquals(220, poor.shortfallCents());
            assertNull(poor.afterCents());
            assertEquals(1_880L, s.quote(Action.SHOP_SELL, "面包", 3, 300, 20).value.afterCents());
            assertFalse(s.quote(Action.SHOP_BUY, "面包", 0, 300, 20).ok);
            assertFalse(s.quote(Action.SHOP_SELL, "面包", 2, Long.MAX_VALUE, 0).ok);
            assertFalse(s.quote(Action.SHOP_SELL, "面包", 1, 300, 301).ok);
            assertEquals(1_000, awaitOk(hub.summary(owner, owner, true)).value.availableCents());
        }
    }

    @Test void lateRepliesMatchOnlyPendingOperationAndPreserveNavigation() {
        var context = new MenuState.Context("shop", 2, "食物", "面包");
        var loading = MenuState.loading(context);
        assertFalse(loading.submit(uuid(1)).ok);
        assertEquals(MenuState.Phase.EMPTY, loading.loaded(Result.success(null), true).phase());
        assertEquals(MenuState.Phase.REJECTED, loading.loaded(Result.fail("error.internal"), true).phase());
        var ready = loading.loaded(Result.success(null), false);
        var pending = ready.submit(uuid(1)).value;
        assertFalse(pending.submit(uuid(2)).ok);
        assertSame(pending, pending.finish(uuid(2), Result.success(null)));
        var unknown = pending.finish(uuid(1), null);
        assertEquals(MenuState.Phase.REVIEW, unknown.phase());
        assertEquals(MenuState.Next.CHECK_RECEIPT, unknown.feedback().next());
        assertFalse(unknown.submit(uuid(2)).ok);
        var finalState = unknown.finish(uuid(1), Result.success(null));
        assertEquals(MenuState.Phase.SUCCESS, finalState.phase());
        assertSame(context, finalState.context());
        assertSame(finalState, finalState.finish(uuid(1), null));
        var changed = pending.finish(uuid(1), Result.fail("asset.changed"));
        assertSame(context, changed.context());
        assertEquals(MenuState.Next.RESELECT, changed.feedback().next());
    }
}
