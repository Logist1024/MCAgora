package dev.mcagora;

import dev.mcagora.market.DeliveryService;
import dev.mcagora.market.DeliveryService.Receipt;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 临时 SQLite + 真实写队列，背包和调度器为替身。不是 Bukkit 或真实存档证据。 */
class DeliveryRecoveryTest {
    private static final UUID OWNER = TestEnv.uuid(1), OTHER = TestEnv.uuid(2), REQUEST = TestEnv.uuid(4);
    private static final byte[] ITEM = "iron:custom-name+enchants".getBytes(StandardCharsets.UTF_8);
    private static final long NOW = TestEnv.millis("2026-12-20T12:00");

    private static long mail(TestEnv env, int qty) throws Exception {
        TestEnv.awaitOk(env.queue.submitTx(c -> {
            DeliveryService.mailInsert(c, OWNER, ITEM, "铭文铁锭", qty, "TEST", NOW);
            return Result.success(null);
        }));
        return env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS).getLast().id();
    }

    private static long pending(TestEnv env, int qty) throws Exception {
        return TestEnv.awaitOk(env.queue.submitTx(c -> Result.success(
                DeliveryService.enqueue(c, OWNER, ITEM, "铭文铁锭", qty, "TEST", NOW)))).value;
    }

    private static void execute(TestEnv env, String sql) throws Exception {
        assertTrue(env.queue.joinNow(c -> {
            try (var st = c.createStatement()) { st.execute(sql); }
            return Result.success(null);
        }).ok);
    }

    private static void reject(TestEnv env, String action) throws Exception {
        execute(env, "CREATE TEMP TRIGGER reject_delivery BEFORE INSERT ON audit_log WHEN NEW.action='"
                + action + "' BEGIN SELECT RAISE(ABORT, 'delivery audit rejected'); END");
    }

    private static Receipt receipt(TestEnv env, String op) throws Exception {
        var receipts = TestEnv.awaitOk(env.delivery.receipts(OWNER, op)).value;
        assertEquals(1, receipts.size());
        return receipts.getFirst();
    }

    @Test
    void allMailAndPendingReservationsRollbackWithAudit() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long a = mail(env, 3), b = mail(env, 5);
            reject(env, "MAIL_CLAIM");
            var attempts = new AtomicInteger();
            DeliveryService.Inventory bag = row -> () -> attempts.incrementAndGet() > 0;
            var failed = env.delivery.claim(OWNER, null, REQUEST, NOW, Runnable::run, bag).get(5, TimeUnit.SECONDS);
            assertEquals("error.internal", failed.code);
            assertEquals(0, attempts.get());
            var rows = env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS);
            assertEquals(2, rows.size());
            assertEquals(a, rows.getFirst().id());
            assertEquals(b, rows.getLast().id());
            assertTrue(TestEnv.awaitOk(env.delivery.receipts(OWNER, null)).value.isEmpty());
            execute(env, "DROP TRIGGER reject_delivery");
            var success = TestEnv.awaitOk(env.delivery.claim(OWNER, null, REQUEST, NOW, Runnable::run, bag));
            assertEquals(8, attempts.get());
            assertEquals(2, success.value.size());
            assertEquals(2, TestEnv.awaitOk(env.delivery.claim(OWNER, null, REQUEST, NOW, Runnable::run, bag)).value.size());
            assertEquals(8, attempts.get());
            long id = pending(env, 2);
            assertEquals(id, env.delivery.takeUndeliveredBatch(10).get(5, TimeUnit.SECONDS).getFirst().id());
            String op = "pending:" + id;
            reject(env, "DELIVERY_START");
            assertFalse(env.delivery.pump(10, Runnable::run, bag).get(5, TimeUnit.SECONDS).ok);
            assertEquals("QUEUED", receipt(env, op).state());
            assertEquals(8, attempts.get());
            execute(env, "DROP TRIGGER reject_delivery");
            var first = env.delivery.pump(10, Runnable::run, bag);
            var second = env.delivery.pump(10, Runnable::run, bag);
            assertEquals(1, TestEnv.awaitOk(first).value.size() + TestEnv.awaitOk(second).value.size());
            assertEquals("DONE", receipt(env, op).state());
            assertEquals(10, attempts.get());
        }
    }

    @Test
    void callerTimeoutAndRetryDoNotCancelOrReplayTheOriginal() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var service = new DeliveryService(env.queue, () -> env.marketRules, () -> NOW + 10);
            var main = new LinkedBlockingQueue<Runnable>();
            long id = mail(env, 3);
            var given = new AtomicInteger();
            DeliveryService.Inventory bag = row -> () -> given.incrementAndGet() > 0;
            var response = service.claim(OWNER, id, REQUEST, NOW, main::add, bag);
            Runnable delayed = main.poll(5, TimeUnit.SECONDS);
            assertNotNull(delayed);
            assertThrows(TimeoutException.class, () -> response.get(1, TimeUnit.MILLISECONDS));
            assertTrue(response.cancel(false));
            assertEquals("APPLYING", TestEnv.awaitOk(service.claim(OWNER, id, REQUEST, NOW,
                    main::add, bag)).value.getFirst().state());
            assertEquals("mail.conflict", service.claim(OWNER, null, REQUEST, NOW, main::add, bag)
                    .get(5, TimeUnit.SECONDS).code);
            assertEquals("mail.not-found", service.claim(OTHER, id, REQUEST, NOW, main::add, bag)
                    .get(5, TimeUnit.SECONDS).code);
            assertEquals("mail.not-found", service.claim(OWNER, id, OTHER, NOW, main::add, bag)
                    .get(5, TimeUnit.SECONDS).code);
            assertTrue(TestEnv.awaitOk(service.receipts(OTHER, REQUEST.toString())).value.isEmpty());
            assertEquals(0, given.get());
            delayed.run();
            var finalReceipt = receipt(env, REQUEST.toString());
            assertEquals("DONE", finalReceipt.state());
            assertEquals(NOW + 10, finalReceipt.updatedAt());
            assertEquals(3, given.get());
            assertTrue(main.isEmpty());
        }
    }

    @Test
    void partialThenDisconnectRequeuesExactlyTheUnmodifiedRemainder() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var calls = new AtomicInteger();
            long id = mail(env, 5);
            var result = TestEnv.awaitOk(env.delivery.claim(OWNER, id, REQUEST, NOW, Runnable::run,
                    row -> {
                        row.itemBytes()[0] = 0; // 平台不可破坏原物模板
                        return () -> calls.incrementAndGet() <= 2;
                    })).value.getFirst();
            assertEquals("MAILED", result.state());
            assertEquals(2, result.given());
            assertEquals(3, result.remaining());
            var rows = env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS);
            assertEquals(1, rows.size());
            assertNotEquals(id, rows.getFirst().id());
            assertEquals(3, rows.getFirst().quantity());
            assertArrayEquals(ITEM, rows.getFirst().itemBytes());
            assertEquals("mail.usage", env.delivery.claim(OWNER, -1L, OTHER, NOW, Runnable::run, r -> () -> true)
                    .get(5, TimeUnit.SECONDS).code);
        }
    }

    @Test
    void unknownOrFailedRefillNeverReplaysAndCanOnlyBeResolvedOnce() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long id = pending(env, 4);
            String op = "pending:" + id;
            var count = new AtomicInteger();
            var result = TestEnv.awaitOk(env.delivery.pump(10, Runnable::run, row -> () -> {
                if (count.incrementAndGet() == 2) throw new IllegalStateException("背包返回前断线");
                return true;
            })).value.getFirst();
            assertEquals("REVIEW", result.state());
            assertEquals(1, result.given());
            assertEquals(3, result.remaining());
            assertTrue(TestEnv.awaitOk(env.delivery.pump(10, Runnable::run, row -> () -> true)).value.isEmpty());
            assertFalse(env.delivery.resolveReview(OWNER, op, id, 0, OTHER, "不能少于已确认量", NOW)
                    .get(5, TimeUnit.SECONDS).ok);
            assertTrue(env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS).isEmpty());
            var resolved = TestEnv.awaitOk(env.delivery.resolveReview(OWNER, op, id, 2, OTHER, "核对测试存档", NOW));
            assertEquals(2, resolved.value.remaining());
            assertFalse(env.delivery.resolveReview(OWNER, op, id, 2, OTHER, "重复核对", NOW)
                    .get(5, TimeUnit.SECONDS).ok);
            var mail = env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS);
            assertEquals(1, mail.size());
            assertEquals(2, mail.getFirst().quantity());
            assertArrayEquals(ITEM, mail.getFirst().itemBytes());
            reject(env, "MAIL_IN");
            var failedRefill = TestEnv.awaitOk(env.delivery.claim(OWNER, mail.getFirst().id(), REQUEST,
                    NOW, Runnable::run, row -> () -> false)).value.getFirst();
            assertEquals("REVIEW", failedRefill.state());
            assertEquals(2, failedRefill.remaining());
            assertTrue(env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS).isEmpty());
        }
    }

    @Test
    void fullMailboxRollsBackFailedEscrowSweepAndReleasesOnce() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            for (int i = 0; i < env.marketRules.mailCapacity(); i++) mail(env, 1);
            pending(env, 9);
            var result = TestEnv.awaitOk(env.delivery.pump(1, Runnable::run, row -> () -> false));
            assertEquals("ESCROW", result.value.getFirst().state());
            TestEnv.awaitOk(env.delivery.claim(OWNER, null, REQUEST, NOW, Runnable::run, row -> () -> true));
            reject(env, "ESCROW_RELEASE");
            assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> env.delivery.escrowSweep(NOW).get(5, TimeUnit.SECONDS));
            assertTrue(env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS).isEmpty());
            execute(env, "DROP TRIGGER reject_delivery");
            assertEquals(1, env.delivery.escrowSweep(NOW).get(5, TimeUnit.SECONDS));
            assertEquals(0, env.delivery.escrowSweep(NOW).get(5, TimeUnit.SECONDS));
            var mail = env.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS);
            assertEquals(1, mail.size());
            assertEquals(9, mail.getFirst().quantity());
            assertArrayEquals(ITEM, mail.getFirst().itemBytes());
        }
    }

    @Test
    void restartQuarantinesUnacknowledgedOperationsButStillPumpsUnstartedOnes() throws Exception {
        var first = TestEnv.create();
        long waiting;
        try (first) {
            long id = mail(first, 7);
            var main = new LinkedBlockingQueue<Runnable>();
            first.delivery.claim(OWNER, id, REQUEST, NOW, main::add, row -> () -> true);
            assertNotNull(main.poll(5, TimeUnit.SECONDS)); // 模拟停服取消主线程任务
            waiting = pending(first, 2);
            first.deleteOnClose = false;
        }
        try (var next = TestEnv.open(first.dbFile, first.rules)) {
            assertEquals(1, TestEnv.awaitOk(next.delivery.recover(NOW + 10)).value);
            assertEquals(0, TestEnv.awaitOk(next.delivery.recover(NOW + 11)).value);
            assertEquals("REVIEW", receipt(next, REQUEST.toString()).state());
            assertEquals(7, receipt(next, REQUEST.toString()).remaining());
            assertEquals("QUEUED", receipt(next, "pending:" + waiting).state());
            var count = new AtomicInteger();
            var result = TestEnv.awaitOk(next.delivery.pump(10, Runnable::run, row -> () -> count.incrementAndGet() > 0));
            assertEquals(1, result.value.size());
            assertEquals(2, count.get());
            assertTrue(next.delivery.mailOf(OWNER).get(5, TimeUnit.SECONDS).isEmpty());
        }
    }
}
