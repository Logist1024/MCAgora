package dev.mcagora;

import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §4.4 存取边界与审计落库。 */
class LedgerOpsTest {

    @Test
    void depositWithdrawBoundary() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID a = TestEnv.uuid(1);
            env.seed(a, "A", 1000L);

            // 存入 5 枚 = 5.00
            var r1 = TestEnv.awaitOk(env.ledger.deposit(a, 500L, 1001L, "inv", "coins=5", "x"));
            assertEquals(500L, r1.value);

            // 提现 3.00
            var r2 = TestEnv.awaitOk(env.ledger.withdraw(a, 300L, 1002L, "inv", "coins=3",
                    "balance.withdraw-insufficient"));
            assertEquals(200L, r2.value);

            // 提现超出余额 → 失败码 + 余额不变
            var r3 = env.ledger.withdraw(a, 201L, 1003L, "inv", "coins=3",
                    "balance.withdraw-insufficient").get(15, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(r3.ok);
            assertEquals("balance.withdraw-insufficient", r3.code);
            assertEquals(200L, env.balanceOf(a));

            // 恰好清空到 0
            var r4 = TestEnv.awaitOk(env.ledger.withdraw(a, 200L, 1004L, "inv", "coins=2",
                    "balance.withdraw-insufficient"));
            assertEquals(0L, r4.value);
        }
    }

    @Test
    void auditRowsWritten() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID a = TestEnv.uuid(1);
            env.seed(a, "A", 1000L);
            TestEnv.awaitOk(env.ledger.deposit(a, 100L, 1001L, "inv", "coins=1", "x"));
            var rows = env.queue.joinNow(conn -> {
                try (var st = conn.createStatement();
                     var rs = st.executeQuery("SELECT action, amount_cents FROM audit_log")) {
                    var list = new java.util.ArrayList<String>();
                    while (rs.next()) list.add(rs.getString(1) + ":" + rs.getLong(2));
                    return dev.mcagora.util.Result.success(list);
                }
            });
            assertTrue(rows.value.stream().anyMatch(s -> s.startsWith("BALANCE_DEPOSIT:100")));
            // 失败操作不留审计（回滚）
            env.ledger.withdraw(a, 99999L, 1002L, "inv", "c", "balance.withdraw-insufficient").get();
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
