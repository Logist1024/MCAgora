package dev.mcagora;

import dev.mcagora.land.LeaseView;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.market.MarketService;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §4.3/§8.5 市场门禁：税费公式（含 §3.8 示例与小额）、卖家离线成交、挂单上限、
 * 到期退还、托管拦截上架、邮箱容量边界、买家离线/背包满、两人争买只成交一次、
 * 买卖并发下余额守恒。
 */
class MarketTest {

    private static final long NOW = TestEnv.millis("2026-12-20T12:00");
    private static final byte[] ITEM_A = "stack-of:IRON_INGOT x32".getBytes();
    private static final byte[] ITEM_B = "stack-of:BREAD x16".getBytes();

    /** 建卖家（u1，某公会成员 → 成员费率 0.5%）与买家（u2），各充值；会长 u3。 */
    private void setupTwoPlayers(TestEnv env, long sellerFund, long buyerFund) throws Exception {
        env.seed(TestEnv.uuid(1), "seller", 0);
        env.seed(TestEnv.uuid(2), "buyer", 0);
        env.seed(TestEnv.uuid(3), "boss", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "卖家公会", "SG", TestEnv.uuid(3), 0));
        TestEnv.awaitOk(env.guilds.invite(g.value.id(), TestEnv.uuid(3), TestEnv.uuid(1), 0));
        TestEnv.awaitOk(env.guilds.accept(TestEnv.uuid(1), g.value.id(), 0));
        env.addFunds(TestEnv.uuid(1), sellerFund);
        env.addFunds(TestEnv.uuid(2), buyerFund);
    }

    private long balance(TestEnv env, int uuid) {
        var acc = env.cache.account(TestEnv.uuid(uuid));
        return acc == null ? 0 : acc.balanceCents();
    }

    private void awaitOk(CompletableFuture<dev.mcagora.util.Result<?>> f) throws Exception {
        var r = f.get(10, TimeUnit.SECONDS);
        if (!r.ok) throw new AssertionError("job failed: " + r);
    }

    // ---------- 成交全流程 + 税费对账（§3.8 示例：100.00 → 5.00 + 0.50 → 卖家 94.50） ----------

    @Test
    void saleChargesTaxAndFeePerSpec() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 100_000, 100_000);
            var listed = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1,
                    10_000, NOW)); // 成交额 100.00
            long id = listed.value.listingId();
            var r = TestEnv.awaitOk(env.market.buy(TestEnv.uuid(2), id, NOW));
            assertEquals(10_000, r.value.paidCents());
            assertEquals(500, r.value.baseTaxCents());      // 基础税 5% = 5.00
            assertEquals(50, r.value.guildFeeCents());      // 成员抽成 0.5% = 0.50
            assertEquals(9_450, r.value.sellerNetCents());  // 卖家实得 94.50
            // 账目守恒：买家 -100.00，卖家 +94.50；税 5.00 回收、抽成 0.50 入卖家公会资金池
            assertEquals(93_000, balance(env, 2), "买家付 100.00，其首笔交易任务同时完成 +30.00");
            assertEquals(112_450, balance(env, 1), "卖家实得 94.50 + 首笔交易任务 +30.00");
            // 买家发货记录（待投递）
            var pending = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(1, pending.size());
            assertEquals(TestEnv.uuid(2), pending.get(0).owner());
            // 交易任务双向 +1（对手方去重）
            var tasks = env.tasks.tasksOf(TestEnv.uuid(1), NOW).get(5, TimeUnit.SECONDS);
            boolean tradeProgressed = tasks.stream()
                    .filter(t -> t.type().equals("TRADE")).anyMatch(t -> t.progress() >= 1);
            assertTrue(tradeProgressed, "卖家交易任务应 +1");
        }
    }

    @Test
    void smallAmountRoundingPerFeeMath() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 10_000, 10_000);
            // 成交额 1.00：基础税 round2(1.00×5%) = 0.05；抽成 round2(1.00×0.5%) = 0.01（HALF_UP）
            var listed = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_B, "面包", 1,
                    100, NOW));
            var r = TestEnv.awaitOk(env.market.buy(TestEnv.uuid(2), listed.value.listingId(), NOW));
            assertEquals(5, r.value.baseTaxCents());
            assertEquals(1, r.value.guildFeeCents());
            assertEquals(94, r.value.sellerNetCents()); // 100 - 5 - 1
            // 小额 0.10：税 0.01（0.005 → HALF_UP 0.01）；抽成 round2(0.10×0.5%)=round2(0.0005)=0.00（<0.005 归零）
            var l2 = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1),
                    "tiny".getBytes(), "碎屑", 1, 10, NOW));
            env.addFunds(TestEnv.uuid(2), 100);
            var r2 = TestEnv.awaitOk(env.market.buy(TestEnv.uuid(2), l2.value.listingId(), NOW));
            assertEquals(1, r2.value.baseTaxCents());
            assertEquals(0, r2.value.guildFeeCents());
            assertEquals(9, r2.value.sellerNetCents());
        }
    }

    @Test
    void offlineSellerGetsPaidInstantly() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 50_000, 100_000);
            var listed = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 2,
                    2_500, NOW));
            // 卖家"离线"（无需在线标记，余额直接记账）
            var r = TestEnv.awaitOk(env.market.buy(TestEnv.uuid(2), listed.value.listingId(), NOW));
            assertEquals(5_000, r.value.paidCents());
            assertEquals(50_000 + 4_725 + 3_000, balance(env, 1), "net 47.25 + 首笔交易任务 +30.00");
        }
    }

    @Test
    void twoBuyersRacingSameListingExactlyOneWins() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 10_000, 50_000);
            env.seed(TestEnv.uuid(3), "buyer2", 0);
            env.addFunds(TestEnv.uuid(3), 50_000);
            var listed = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1,
                    5_000, NOW));
            long id = listed.value.listingId();
            var f1 = env.market.buy(TestEnv.uuid(2), id, NOW);
            var f2 = env.market.buy(TestEnv.uuid(3), id, NOW);
            var r1 = f1.get(10, TimeUnit.SECONDS);
            var r2 = f2.get(10, TimeUnit.SECONDS);
            assertEquals(1, (r1.ok ? 1 : 0) + (r2.ok ? 1 : 0), "两人争买同一挂单只成交一次");
            long b2 = balance(env, 2), b3 = balance(env, 3);
            assertEquals(1, (b2 == 50_000 ? 1 : 0) + (b3 == 50_000 ? 1 : 0), "败方余额不动");
            // 发货记录恰一条
            var pending = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(1, pending.size());
        }
    }

    @Test
    void listingLimitTenPerPlayer() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 1_000, 0);
            for (int i = 0; i < 10; i++) {
                TestEnv.awaitOk(env.market.list(TestEnv.uuid(1),
                        ("item" + i).getBytes(), "物" + i, 1, 100, NOW));
            }
            var over = env.market.list(TestEnv.uuid(1), "x".getBytes(), "第十一件", 1, 100, NOW);
            assertEquals("market.list-limit", over.get(5, TimeUnit.SECONDS).code);
            // 取消一件后可再上
            TestEnv.awaitOk(env.market.cancel(TestEnv.uuid(1), 1, NOW));
            TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), "y".getBytes(), "再上", 1, 100, NOW));
        }
    }

    @Test
    void escrowBlocksNewListings() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 10_000, 0);
            // 制造托管（模拟邮箱满时退还）：直接走队列 escrowInsert
            env.queue.joinNow(conn -> {
                DeliveryService.escrowInsert(conn, TestEnv.uuid(1), ITEM_B, "面包", 1,
                        DeliveryService.REASON_MARKET_RETURN, NOW);
                return dev.mcagora.util.Result.success(null);
            });
            var blocked = env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1, 100, NOW);
            assertEquals("market.escrow-block", blocked.get(5, TimeUnit.SECONDS).code);
            // 清掉托管（escrowSweep 需要 mailbox 空间 → 直接删）
            env.queue.joinNow(conn -> {
                try (var st = conn.createStatement()) {
                    st.execute("DELETE FROM market_escrow");
                }
                return dev.mcagora.util.Result.success(null);
            });
            TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1, 100, NOW));
        }
    }

    @Test
    void expiryReturnsItemViaDelivery() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 10_000, 0);
            TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1, 500, NOW));
            // 48h+ 未售 → 清扫下架并退还
            long later = NOW + 49L * 3_600_000;
            int n = env.market.sweepExpired(later).get(5, TimeUnit.SECONDS);
            assertEquals(1, n);
            var pending = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(1, pending.size());
            assertEquals(TestEnv.uuid(1), pending.get(0).owner());
            assertEquals(DeliveryService.REASON_MARKET_RETURN, pending.get(0).reason());
            // 未到期不扫
            TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_B, "面包", 1, 500, NOW));
            assertEquals(0, env.market.sweepExpired(NOW + 1000).get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void claimAuditFailureKeepsMail() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var owner = TestEnv.uuid(1);
            env.seed(owner, "tester", NOW);
            assertTrue(env.queue.joinNow(c -> {
                DeliveryService.mailInsert(c, owner, ITEM_A, "铁锭", 2, "TEST", NOW);
                return Result.success(null);
            }).ok);
            var before = env.delivery.mailOf(owner).get(5, TimeUnit.SECONDS);
            assertEquals(1, before.size());
            long id = before.getFirst().id();
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) {
                    s.execute("""
                            CREATE TEMP TRIGGER m1_claim_fail BEFORE INSERT ON audit_log
                            WHEN NEW.action = 'MAIL_CLAIM'
                            BEGIN SELECT RAISE(ABORT, 'M1 test: reject claim audit'); END
                            """);
                }
                return Result.success(null);
            }).ok);
            var failed = env.delivery.claim(owner, id, TestEnv.uuid(20), NOW, Runnable::run,
                    row -> { throw new AssertionError("审计失败不应触及背包"); }).get(5, TimeUnit.SECONDS);
            assertEquals("error.internal", failed.code);
            assertTrue(TestEnv.awaitOk(env.delivery.receipts(owner, null)).value.isEmpty());
            var counts = env.queue.joinNow(c -> {
                try (var s = c.createStatement(); var rs = s.executeQuery(
                        "SELECT COUNT(*) FROM audit_log WHERE action='MAIL_CLAIM'")) {
                    rs.next();
                    return Result.success(java.util.List.of(rs.getInt(1), DeliveryService.mailCount(c, owner)));
                }
            });
            assertTrue(counts.ok);
            assertEquals(0, counts.value.get(0));
            assertEquals(1, counts.value.get(1), "领取审计失败必须保留原邮件");
            var kept = env.delivery.mailOf(owner).get(5, TimeUnit.SECONDS).getFirst();
            assertEquals(id, kept.id());
            assertEquals(owner, kept.owner());
            assertArrayEquals(ITEM_A, kept.itemBytes());
            assertEquals(2, kept.quantity());
        }
    }

    @Test
    void mailCapacityBoundaryAndOverflow() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            env.seed(TestEnv.uuid(1), "packrat", 0);
            int cap = env.marketRules.mailCapacity();
            assertEquals(36, cap);
            // 灌满 36
            for (int i = 0; i < cap; i++) {
                final int idx = i;
                env.queue.joinNow(conn -> {
                    DeliveryService.mailInsert(conn, TestEnv.uuid(1),
                            ("m" + idx).getBytes(), "邮件" + idx, 1, "TEST", NOW);
                    return dev.mcagora.util.Result.success(null);
                });
            }
            // 第 37 件应进托管
            env.queue.joinNow(conn -> {
                DeliveryService.toMailOrEscrow(conn, TestEnv.uuid(1), ITEM_A, "溢出件", 1,
                        "TEST", NOW, cap);
                return dev.mcagora.util.Result.success(null);
            });
            long mail = env.queue.joinNow(conn ->
                    dev.mcagora.util.Result.success((long) DeliveryService.mailCount(conn, TestEnv.uuid(1)))).value;
            assertEquals(36, mail);
            boolean escrow = env.queue.joinNow(conn ->
                    dev.mcagora.util.Result.success(DeliveryService.hasEscrow(conn, TestEnv.uuid(1)))).value;
            assertTrue(escrow);
            // 领取 2 件 → 托管自动转入
            var mailRows = env.delivery.mailOf(TestEnv.uuid(1)).get(5, TimeUnit.SECONDS);
            for (int i = 0; i < 2; i++) {
                TestEnv.awaitOk(env.delivery.claim(TestEnv.uuid(1), mailRows.get(i).id(), TestEnv.uuid(20 + i),
                        NOW, Runnable::run, row -> () -> true));
            }
            env.delivery.escrowSweep(NOW).get(5, TimeUnit.SECONDS);
            mail = env.queue.joinNow(conn ->
                    dev.mcagora.util.Result.success((long) DeliveryService.mailCount(conn, TestEnv.uuid(1)))).value;
            assertEquals(35, mail, "腾出空间后托管自动转入（34+1，仅 1 件托管）");
            escrow = env.queue.joinNow(conn ->
                    dev.mcagora.util.Result.success(DeliveryService.hasEscrow(conn, TestEnv.uuid(1)))).value;
            assertEquals(false, escrow, "托管应清空");
        }
    }

    @Test
    void selfBuyRejected() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 10_000, 0);
            var listed = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1,
                    100, NOW));
            var r = env.market.buy(TestEnv.uuid(1), listed.value.listingId(), NOW);
            assertEquals("market.self-buy", r.get(5, TimeUnit.SECONDS).code);
        }
    }

    @Test
    void buyRequiresBuyerOnlineOrMailFallbackInvariant() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 10_000, 100_000);
            var listed = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1,
                    100, NOW));
            TestEnv.awaitOk(env.market.buy(TestEnv.uuid(2), listed.value.listingId(), NOW));
            // 统一模式：待投递记录落库后，无论买家在线与否均不丢——
            // 投递失败/离线的物品经 DeliveryService.pump 回填进邮箱（或满则托管）
            var pending = env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS);
            assertEquals(1, pending.size());
            // 模拟"背包放不下"：溢出回邮箱
            var delivered = TestEnv.awaitOk(env.delivery.pump(10, Runnable::run, row -> () -> false));
            assertEquals("MAILED", delivered.value.getFirst().state());
            var mail = env.delivery.mailOf(TestEnv.uuid(2)).get(5, TimeUnit.SECONDS);
            assertEquals(1, mail.size());
            assertEquals("铁锭", mail.get(0).itemName());
        }
    }

    @Test
    void concurrentBuysKeepMoneyConserved() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            setupTwoPlayers(env, 20_000, 60_000);
            // 3 单挂单 ×2 买家并发抢 6 次 → 恰 3 次成交，货币守恒
            long[] ids = new long[3];
            for (int i = 0; i < 3; i++) {
                var l = TestEnv.awaitOk(env.market.list(TestEnv.uuid(1), ITEM_A, "铁锭", 1,
                        1_000, NOW));
                ids[i] = l.value.listingId();
            }
            var futures = new java.util.ArrayList<CompletableFuture<dev.mcagora.util.Result<MarketService.BuyResult>>>();
            for (long id : ids) {
                futures.add(env.market.buy(TestEnv.uuid(2), id, NOW));
                futures.add(env.market.buy(TestEnv.uuid(2), id, NOW));
            }
            int wins = 0;
            for (var f : futures) {
                var r = f.get(10, TimeUnit.SECONDS);
                if (r.ok) wins++;
            }
            assertEquals(3, wins);
            assertEquals(60_000, balance(env, 2), "-3×10.00 + 交易任务 +30.00");
            assertEquals(20_000 + 3 * (1_000 - 50 - 5) + 3_000, balance(env, 1), "3×net9.45 + 首笔交易任务 +30.00");
            // 无负余额
            assertTrue(balance(env, 1) >= 0);
            assertTrue(balance(env, 2) >= 0);
        }
    }
}
