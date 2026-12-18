package dev.mcagora;

import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §11.3 并发一致性压测（DoD：串行队列并发压测无账目错）：
 * 多线程并发提交 提现/存入/捐献，串行队列顺序执行后必须满足：
 * 1) 无负余额（余额不足必以业务失败码返回，绝不出现负数或 SQL CHECK 异常）；
 * 2) 账目守恒：玩家余额 = 初始 + Σ存入 − Σ提现成功 − Σ捐献成功；资金池 = Σ捐献成功；
 * 3) 每笔失败（回滚）不留任何部分变更。
 */
class LedgerConcurrencyTest {

    @Test
    void concurrentWithdrawDepositDonateStayConsistent() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID alice = TestEnv.uuid(1), bob = TestEnv.uuid(2);
            env.seed(alice, "alice", t);
            env.seed(bob, "bob", t);
            env.addFunds(alice, 500_00L); // 500.00
            env.addFunds(bob, 500_00L);

            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", alice, t));
            int guildId = g.value.id();

            int threads = 8;
            int opsPerThread = 60;
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            record OpLog(String type, long amount, boolean ok) {}
            List<OpLog> log = java.util.Collections.synchronizedList(new ArrayList<>());

            String aliceKey = alice.toString();
            for (int th = 0; th < threads; th++) {
                CompletableFuture<Void> f = CompletableFuture.runAsync(() -> {
                    for (int i = 0; i < opsPerThread; i++) {
                        UUID who = ThreadLocalRandom.current().nextBoolean() ? alice : bob;
                        String whoKey = who.toString();
                        int kind = ThreadLocalRandom.current().nextInt(3);
                        long amount = 100L * (1 + ThreadLocalRandom.current().nextInt(5)); // 1.00~5.00
                        CompletableFuture<dev.mcagora.util.Result<Long>> job;
                        String type;
                        switch (kind) {
                            case 0 -> {
                                type = "withdraw:" + whoKey;
                                job = env.ledger.withdraw(who, amount, t,
                                        "test", "c", "insufficient");
                            }
                            case 1 -> {
                                type = "deposit:" + whoKey;
                                job = env.ledger.deposit(who, amount, t, "test", "c", "err");
                            }
                            default -> {
                                type = "donate:" + whoKey;
                                job = env.guilds.donate(guildId, who, amount, t)
                                        .thenApply(r -> r.ok
                                                ? dev.mcagora.util.Result.success(r.value.newFundCents())
                                                : dev.mcagora.util.Result.<Long>fail(r.code, r.args));
                            }
                        }
                        try {
                            var r = job.get(15, java.util.concurrent.TimeUnit.SECONDS);
                            log.add(new OpLog(type, amount, r.ok));
                        } catch (Exception e) {
                            throw new RuntimeException("job crashed (queue/tx broken): " + type, e);
                        }
                    }
                });
                futures.add(f);
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

            // 统计
            long deposits = 0, withdraws = 0, donations = 0;
            long depositCount = 0, withdrawFail = 0;
            for (OpLog op : log) {
                if (!op.ok) {
                    assertTrue(op.type.startsWith("withdraw") || op.type.startsWith("donate"),
                            "存入不应失败: " + op.type);
                    withdrawFail++;
                    continue;
                }
                switch (op.type.split(":")[0]) {
                    case "withdraw" -> withdraws += op.amount;
                    case "deposit" -> {
                        deposits += op.amount;
                        depositCount++;
                    }
                    case "donate" -> donations += op.amount;
                    default -> throw new AssertionError(op.type);
                }
            }

            // 诊断输出：数据库真值 vs 缓存 vs 日志统计
            var dbTruth = env.queue.joinNow(conn -> {
                try (var st = conn.createStatement();
                     var rs = st.executeQuery("SELECT uuid, balance_cents FROM players");
                     var st2 = conn.createStatement();
                     var rs2 = st2.executeQuery("SELECT SUM(amount_cents) FROM audit_log "
                             + "WHERE action='BALANCE_WITHDRAW'")) {
                    var m = new java.util.LinkedHashMap<String, Long>();
                    while (rs.next()) m.put(rs.getString(1), rs.getLong(2));
                    rs2.next();
                    m.put("__audit_withdraw_sum", rs2.getLong(1));
                    var st3 = conn.createStatement();
                    var rs3 = st3.executeQuery("SELECT SUM(amount_cents) FROM audit_log "
                            + "WHERE action='FUND_DONATE'");
                    rs3.next();
                    m.put("__audit_donate_sum", rs3.getLong(1));
                    var st4 = conn.createStatement();
                    var rs4 = st4.executeQuery("SELECT COUNT(*) FROM audit_log "
                            + "WHERE action='BALANCE_DEPOSIT'");
                    rs4.next();
                    m.put("__audit_deposit_count", rs4.getLong(1));
                    return dev.mcagora.util.Result.success(m);
                }
            });
            System.out.println("[diag] DB=" + dbTruth.value);
            System.out.println("[diag] cache alice=" + env.balanceOf(alice) + " bob=" + env.balanceOf(bob)
                    + " fund=" + env.cache.guild(guildId).fundCents());
            System.out.println("[diag] log deposits=" + deposits + " withdraws=" + withdraws
                    + " donations=" + donations + " depositCount=" + depositCount
                    + " withdrawFail=" + withdrawFail + " totalOps=" + log.size());

            // 1) 守恒（并发竞态下也不会错账）；初始总额 = 2 × 500.00 = 1000.00
            assertEquals(2 * 500_00L + deposits - withdraws - donations, env.balanceOf(alice)
                    + env.balanceOf(bob));
            assertEquals(donations, env.cache.guild(guildId).fundCents());

            // 2) 单个玩家余额也必须守恒
            long aliceDonations = 0, bobDonations = 0, aliceWithdraws = 0, bobWithdraws = 0;
            long aliceDeposits = 0, bobDeposits = 0;
            for (OpLog op : log) {
                if (!op.ok) continue;
                String kind = op.type.split(":")[0];
                boolean isAlice = op.type.endsWith(aliceKey);
                switch (kind) {
                    case "withdraw" -> { if (isAlice) aliceWithdraws += op.amount; else bobWithdraws += op.amount; }
                    case "deposit" -> { if (isAlice) aliceDeposits += op.amount; else bobDeposits += op.amount; }
                    case "donate" -> { if (isAlice) aliceDonations += op.amount; else bobDonations += op.amount; }
                    default -> { }
                }
            }
            assertEquals(500_00L + aliceDeposits - aliceWithdraws - aliceDonations, env.balanceOf(alice));
            assertEquals(500_00L + bobDeposits - bobWithdraws - bobDonations, env.balanceOf(bob));

            // 3) 无负余额兜底确认（DB CHECK 存在，且串行队列下 withdraw 原子判定）
            assertTrue(env.balanceOf(alice) >= 0);
            assertTrue(env.balanceOf(bob) >= 0);
        }
    }

    @Test
    void donateRaceNeverNegativeFundOrBalance() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID u = TestEnv.uuid(1);
            env.seed(u, "u", t);
            env.addFunds(u, 100L); // 仅 1.00
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", u, t));

            int n = 100;
            List<CompletableFuture<dev.mcagora.util.Result<Long>>> jobs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                jobs.add(env.guilds.donate(g.value.id(), u, 100L, t)
                        .thenApply(r -> r.ok ? dev.mcagora.util.Result.success(0L)
                                : dev.mcagora.util.Result.<Long>fail(r.code)));
            }
            int okCount = 0;
            for (var j : jobs) {
                var r = j.get(15, java.util.concurrent.TimeUnit.SECONDS);
                if (r.ok) okCount++;
                else assertEquals("guild.deposit-insufficient", r.code);
            }
            // 余额只够 1 次 1.00 捐献：串行队列保证恰好一次成功
            assertEquals(1, okCount);
            assertEquals(100L, env.cache.guild(g.value.id()).fundCents());
            assertEquals(0L, env.balanceOf(u));
        }
    }
}
