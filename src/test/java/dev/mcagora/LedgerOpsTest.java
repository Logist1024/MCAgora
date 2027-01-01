package dev.mcagora;

import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 钱包入账、扣款边界与审计落库。 */
class LedgerOpsTest {

    @Test
    void depositWithdrawBoundary() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID a = TestEnv.uuid(1);
            env.seed(a, "A", 1000L);

            var wallet = env.ledger.wallet();
            var r1 = TestEnv.awaitOk(wallet.credit(a, "in", 500, "TEST", 1001));
            assertEquals(500L, r1.value.after().availableCents());

            var r2 = TestEnv.awaitOk(wallet.debit(a, "out", 300, "TEST", 1002));
            assertEquals(200L, r2.value.after().availableCents());

            // 扣款超出余额 → 失败码 + 余额不变
            var r3 = wallet.debit(a, "over", 201, "TEST", 1003).get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(r3.ok);
            assertEquals("wallet.insufficient", r3.code);
            assertEquals(200L, env.balanceOf(a));

            // 恰好清空到 0
            var r4 = TestEnv.awaitOk(wallet.debit(a, "end", 200, "TEST", 1004));
            assertEquals(0L, r4.value.after().availableCents());
        }
    }

    @Test
    void auditRowsWritten() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID a = TestEnv.uuid(1);
            env.seed(a, "A", 1000L);
            TestEnv.awaitOk(env.ledger.wallet().credit(a, "in", 100, "TEST", 1001));
            var rows = env.queue.joinNow(conn -> {
                try (var st = conn.createStatement();
                     var rs = st.executeQuery("SELECT action, amount_cents FROM audit_log")) {
                    var list = new java.util.ArrayList<String>();
                    while (rs.next()) list.add(rs.getString(1) + ":" + rs.getLong(2));
                    return dev.mcagora.util.Result.success(list);
                }
            });
            assertTrue(rows.value.stream().anyMatch(s -> s.startsWith("WALLET_CREDIT:100")));
            // 失败操作不留审计（回滚）
            env.ledger.wallet().debit(a, "over", 99999, "TEST", 1002).get();
            var count = env.queue.joinNow(conn -> {
                try (var st = conn.createStatement();
                     var rs = st.executeQuery("SELECT COUNT(*) FROM audit_log")) {
                    rs.next();
                    return dev.mcagora.util.Result.success(rs.getInt(1));
                }
            });
            assertEquals(1, count.value);
        }
    }
}
