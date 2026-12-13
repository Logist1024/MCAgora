package com.mcagora.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 串行写队列并发压测（§12.2 P1 DoD：并发压测无账目错误）。
 *
 * <p>模型：8 线程各 500 笔随机转账，总账恒等不变；扣款为负在事务内被拒并回滚；
 * 中途抛异常的转账整体回滚。</p>
 */
class WriteQueueConcurrencyTest {

    private Database db;
    private File dbFile;
    private static final int THREADS = 8;
    private static final int OPS_PER_THREAD = 500;
    private static final int ACCOUNTS = 8;
    private static final long INIT_CENTS = 10000;

    @BeforeEach
    void setUp() throws IOException {
        dbFile = Files.createTempFile("mcagora-test-", ".db").toFile();
        db = new Database(Logger.getLogger("test"), dbFile);
        try {
            db.open();
        } catch (Exception e) {
            throw new IllegalStateException("数据库打开失败", e);
        }
        // 初始账户
        try {
            db.submitSync("init-accounts", conn -> {
                for (int i = 0; i < ACCOUNTS; i++) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO player_accounts(uuid, name, balance_cents, created_at, updated_at)
                            VALUES (?,?,?,?,?)
                            """)) {
                        ps.setString(1, "test-uuid-" + i);
                        ps.setString(2, "player" + i);
                        ps.setLong(3, INIT_CENTS);
                        ps.setLong(4, System.currentTimeMillis());
                        ps.setLong(5, System.currentTimeMillis());
                        ps.executeUpdate();
                    }
                }
                return null;
            });
        } catch (Exception e) {
            throw new IllegalStateException("初始账户失败", e);
        }
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
        if (dbFile != null && dbFile.exists()) {
            dbFile.delete();
        }
        File wal = new File(dbFile.getParent(), dbFile.getName() + "-wal");
        if (wal.exists()) {
            wal.delete();
        }
        File shm = new File(dbFile.getParent(), dbFile.getName() + "-shm");
        if (shm.exists()) {
            shm.delete();
        }
    }

    private long totalCents() throws Exception {
        Long v = db.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT SUM(balance_cents) FROM player_accounts");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1;
            }
        });
        return v == null ? -1 : v;
    }

    private long balanceOf(String uuid) throws Exception {
        Long v = db.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT balance_cents FROM player_accounts WHERE uuid=?")) {
                ps.setString(1, uuid);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : -1;
                }
            }
        });
        return v == null ? -1 : v;
    }

    /** 模拟转账事务：from → to（from 不足为负则整笔回滚）。 */
    private void transfer(String from, String to, long cents) throws Exception {
        db.submitSync("transfer", conn -> {
            long fromBal;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT balance_cents FROM player_accounts WHERE uuid=?")) {
                ps.setString(1, from);
                try (ResultSet rs = ps.executeQuery()) {
                    fromBal = rs.next() ? rs.getLong(1) : -1;
                }
            }
            if (fromBal < cents) {
                throw new ArithmeticException("余额不足");
            }
            exec(conn, "UPDATE player_accounts SET balance_cents=balance_cents-?, updated_at=? WHERE uuid=?",
                    cents, System.currentTimeMillis(), from);
            exec(conn, "UPDATE player_accounts SET balance_cents=balance_cents+?, updated_at=? WHERE uuid=?",
                    cents, System.currentTimeMillis(), to);
            return null;
        });
    }

    private void exec(java.sql.Connection conn, String sql, Object... args) throws java.sql.SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
        }
    }

    @Test
    void concurrentTransfersPreserveTotalBalance() throws Exception {
        long expected = THREADS * 0L + ACCOUNTS * INIT_CENTS;
        assertEquals(expected, totalCents(), "初始总账");

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch latch = new CountDownLatch(THREADS);
        AtomicInteger rejected = new AtomicInteger();
        Random random = new Random(42);

        for (int t = 0; t < THREADS; t++) {
            final int threadId = t;
            pool.submit(() -> {
                try {
                    for (int op = 0; op < OPS_PER_THREAD; op++) {
                        int from = random.nextInt(ACCOUNTS);
                        int to;
                        do {
                            to = random.nextInt(ACCOUNTS);
                        } while (to == from);
                        long cents = 1 + random.nextInt(200);
                        try {
                            transfer("test-uuid-" + from, "test-uuid-" + to, cents);
                        } catch (Exception e) {
                            // 余额不足被拒（事务回滚）—— 属正常业务拒绝
                            if (e.getCause() instanceof ArithmeticException
                                    || (e.getMessage() != null && e.getMessage().contains("余额不足"))) {
                                rejected.incrementAndGet();
                            } else {
                                throw new RuntimeException("非预期失败", e);
                            }
                        }
                    }
                } catch (RuntimeException fatal) {
                    // 记录并让 latch 继续释放（最终断言总账会暴露错误）
                    fatal.printStackTrace();
                } finally {
                    latch.countDown();
                }
                // 抑制未使用警告
                if (threadId < 0) {
                    System.out.println("unreachable");
                }
            });
        }
        assertTrue(latch.await(120, TimeUnit.SECONDS), "压测未按时完成");
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));

        assertEquals(expected, totalCents(), "并发压测后总账不变（无账目错误）");
        assertNull(db.writeQueue().lastFailure(), "写队列无 SQL 层失败");
        System.out.println("[压测] " + THREADS + "线程 × " + OPS_PER_THREAD + " 笔 = "
                + (THREADS * OPS_PER_THREAD) + " 笔提交，其中 " + rejected.get() + " 笔因余额不足被事务拒绝");
    }

    @Test
    void rollbackKeepsBalanceIntact() throws Exception {
        String from = "test-uuid-0";
        long before = balanceOf(from);
        try {
            db.submitSync("must-rollback", conn -> {
                exec(conn, "UPDATE player_accounts SET balance_cents=balance_cents-5000 WHERE uuid=?", from);
                throw new ArithmeticException("事务后半段失败");
            });
        } catch (Exception expected) {
            // 预期失败
        }
        assertEquals(before, balanceOf(from), "回滚后余额不变");
    }

    @Test
    void negativeBalanceRejected() throws Exception {
        String from = "test-uuid-0";
        long before = balanceOf(from);
        try {
            transfer(from, "test-uuid-1", before + 1); // 超额扣款
        } catch (Exception expected) {
            // 拒绝
        }
        assertEquals(before, balanceOf(from), "超额扣款被拒，余额不变");
    }
}
