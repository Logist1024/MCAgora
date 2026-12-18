package dev.mcagora;

import dev.mcagora.support.TestEnv;
import dev.mcagora.task.TaskService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §4.5/§8.6 门禁：任务刷新/防刷、奖励只发一次、签到连签与中断、在线奖励上限。 */
class TasksDailyTest {

    private static final long DAY1 = TestEnv.millis("2026-12-20T12:00");
    private static final long DAY1_LATER = TestEnv.millis("2026-12-20T18:00");
    private static final long DAY2 = TestEnv.millis("2026-12-21T09:00");
    private static final long DAY8 = TestEnv.millis("2026-12-27T09:00");

    private long balance(TestEnv env, UUID u) {
        var acc = env.cache.account(u);
        return acc == null ? 0 : acc.balanceCents();
    }

    private dev.mcagora.task.TaskService.TaskView taskOf(TestEnv env, UUID u, String type) throws Exception {
        return env.tasks.tasksOf(u, DAY1).get(5, java.util.concurrent.TimeUnit.SECONDS)
                .stream().filter(t -> t.type().equals(type)).findFirst().orElseThrow();
    }

    // ---------- 每日 3 任务：生成、跨天刷新、稳定 ----------

    @Test
    void threeTasksPerDayRefreshedAtDayBoundary() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            var day1 = env.tasks.tasksOf(u, DAY1).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(3, day1.size());
            var types = day1.stream().map(dev.mcagora.task.TaskService.TaskView::type).sorted().toList();
            assertEquals(List.of("GATHER", "KILL", "TRADE"), types, "三类各一");
            // 同日再读：稳定不变（progress 保留）
            awaitOk2(env.tasks.flushProgress(u, "GATHER", 5, DAY1_LATER));
            var again = env.tasks.tasksOf(u, DAY1_LATER).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(day1.size(), again.size());
            assertEquals(5, again.stream().filter(t -> t.type().equals("GATHER"))
                    .findFirst().orElseThrow().progress());
            // 跨天：新 3 个、进度归零
            var day2 = env.tasks.tasksOf(u, DAY2).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(3, day2.size());
            assertEquals(0, day2.stream().filter(t -> t.type().equals("GATHER"))
                    .findFirst().orElseThrow().progress());
            // 离线多天（直接跳到第 8 天）→ 正确生成当天任务
            var day8 = env.tasks.tasksOf(u, DAY8).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(3, day8.size());
        }
    }

    private static <T> void awaitOk2(java.util.concurrent.CompletableFuture<dev.mcagora.util.Result<T>> f)
            throws Exception {
        var r = f.get(10, java.util.concurrent.TimeUnit.SECONDS);
        if (!r.ok) throw new AssertionError("job failed: " + r);
    }

    // ---------- 完成发奖一次 + 防刷（超额进度只发一次） ----------

    @Test
    void rewardsPaidExactlyOncePerTask() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            int target = env.marketRules.gatherTarget();
            // 超额一次性推进
            awaitOk2(env.tasks.flushProgress(u, "GATHER", target + 100, DAY1));
            assertEquals(3000, balance(env, u), "采集完成 +30.00");
            var t = env.tasks.tasksOf(u, DAY1).get(5, java.util.concurrent.TimeUnit.SECONDS)
                    .stream().filter(x -> x.type().equals("GATHER")).findFirst().orElseThrow();
            assertTrue(t.completed());
            assertEquals(target, t.progress(), "进度封顶");
            // 再推进：无重复奖励
            awaitOk2(env.tasks.flushProgress(u, "GATHER", 10, DAY1_LATER));
            assertEquals(3000, balance(env, u), "奖励只发一次");
        }
    }

    @Test
    void allDoneBonusPaidOnce() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            awaitOk2(env.tasks.flushProgress(u, "GATHER", env.marketRules.gatherTarget(), DAY1));
            awaitOk2(env.tasks.flushProgress(u, "KILL", env.marketRules.killTarget(), DAY1));
            assertEquals(7000, balance(env, u)); // 30 + 40
            // 完成第三格 → 触发 +50
            var trade = TaskView(env, u);
            awaitOk2(env.tasks.flushProgress(u, "TRADE", trade.target(), DAY1));
            assertEquals(15000, balance(env, u), "30+40+30 任务奖 + 50 全完成加成");
            // 重复触发进度不再发
            awaitOk2(env.tasks.flushProgress(u, "TRADE", 10, DAY1_LATER));
            assertEquals(15000, balance(env, u), "加成与任务奖励均只发一次");
        }
    }

    private dev.mcagora.task.TaskService.TaskView TaskView(TestEnv env, UUID u) throws Exception {
        return taskOf(env, u, "TRADE");
    }

    // ---------- 交易任务：对手方当日只计一次、自成交不计 ----------

    @Test
    void tradePartnerDeduplication() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID a = TestEnv.uuid(1), b = TestEnv.uuid(2), c = TestEnv.uuid(3);
            env.seed(a, "a", 0);
            env.seed(b, "b", 0);
            env.seed(c, "c", 0);
            env.queue.joinNow(conn -> {
                TaskService.progressTrade(conn, a, b, DAY1, env.marketRules, TestEnv.ZONE);
                TaskService.progressTrade(conn, a, b, DAY1_LATER, env.marketRules, TestEnv.ZONE); // 同对手
                TaskService.progressTrade(conn, a, c, DAY1_LATER, env.marketRules, TestEnv.ZONE); // 新对手
                return dev.mcagora.util.Result.success(null);
            });
            assertEquals(1, taskOf(env, a, "TRADE").progress(), "首笔完成后进度封顶（目标 1）");
            assertEquals(1, taskOf(env, b, "TRADE").progress());
            // 自成交不计
            env.queue.joinNow(conn -> {
                TaskService.progressTrade(conn, a, a, DAY1, env.marketRules, TestEnv.ZONE);
                return dev.mcagora.util.Result.success(null);
            });
            assertEquals(1, taskOf(env, a, "TRADE").progress(), "自成交不计");
            // 第二天：去重按日重置
            env.queue.joinNow(conn -> {
                TaskService.progressTrade(conn, a, b, DAY2, env.marketRules, TestEnv.ZONE);
                return dev.mcagora.util.Result.success(null);
            });
            var t2 = env.tasks.tasksOf(a, DAY2).get(5, java.util.concurrent.TimeUnit.SECONDS)
                    .stream().filter(x -> x.type().equals("TRADE")).findFirst().orElseThrow();
            assertEquals(1, t2.progress());
        }
    }

    // ---------- 签到：连签、第 7 天 100、中断归 1、防重复 ----------

    @Test
    void checkinStreakAndBreak() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            long total = 0;
            // 连签 7 天：6×20 + 第 7 天 100
            for (int d = 1; d <= 7; d++) {
                long t = TestEnv.millis("2026-12-%02dT09:00".formatted(d));
                var r = awaitOk2r(env.daily.checkin(u, t));
                assertNotNull(r, "第 " + d + " 天应签到成功");
                long expect = (d == 7) ? 10_000 : 2_000;
                assertEquals(expect, r.rewardCents(), "第 " + d + " 天奖励");
                total += expect;
                assertEquals(total, balance(env, u));
            }
            // 同日重复拒绝
            var dup = env.daily.checkin(u, TestEnv.millis("2026-12-07T20:00")).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(dup.ok, "同日重复签到应拒绝");
            // 中断两天 → 归 1
            var again = awaitOk2r(env.daily.checkin(u, TestEnv.millis("2026-12-30T09:00")));
            assertEquals(1, again.streak(), "中断后连签计数归 1");
            assertEquals(2_000, again.rewardCents());
        }
    }

    private dev.mcagora.task.DailyService.CheckinResult awaitOk2r(
            java.util.concurrent.CompletableFuture<dev.mcagora.util.Result<dev.mcagora.task.DailyService.CheckinResult>> f)
            throws Exception {
        var r = f.get(10, java.util.concurrent.TimeUnit.SECONDS);
        if (!r.ok) throw new AssertionError("job failed: " + r);
        return r.value;
    }

    // ---------- 在线奖励：区间发放、每日上限、重启不丢 ----------

    @Test
    void onlineRewardIntervalAndDailyCap() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            List<UUID> online = List.of(u);
            // 29 分钟：无奖励
            awaitOk2(env.daily.onlineTick(online, 29 * 60, DAY1));
            assertEquals(0, balance(env, u));
            // 再 1 分钟 → 30 分钟 → +10.00
            awaitOk2(env.daily.onlineTick(online, 60, DAY1_LATER));
            assertEquals(1_000, balance(env, u));
            // 大步推进：再 8 小时 → 上限 80.00（已 10，再发 70）
            awaitOk2(env.daily.onlineTick(online, 8 * 3600, DAY1_LATER));
            assertEquals(8_000, balance(env, u), "每日上限 80.00");
            // 次日重置
            awaitOk2(env.daily.onlineTick(online, 30 * 60, DAY2));
            assertEquals(9_000, balance(env, u));
            // 时长持久化：跨 env 重开后仍在
        }
    }

    @Test
    void onlineSecondsSurviveRestart() throws Exception {
        java.nio.file.Path file;
        try (TestEnv env = TestEnv.create()) {
            file = env.dbFile;
            env.deleteOnClose = false;
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            awaitOk2(env.daily.onlineTick(List.of(u), 25 * 60, DAY1));
        }
        try (TestEnv env2 = TestEnv.open(file,
                new dev.mcagora.guild.GuildRules(2, 12, 2, 5, 30, 5,
                        5 * 60_000L, true, 24 * 3_600_000L, 30, 7,
                        new java.math.BigDecimal("0.002"), new java.math.BigDecimal("0.005")))) {
            UUID u = TestEnv.uuid(1);
            // 重启后补 5 分钟 → 累计 30 分钟 → 发奖（时长未丢）
            awaitOk2(env2.daily.onlineTick(List.of(u), 5 * 60, DAY1_LATER));
            assertEquals(1_000, balance(env2, u));
        } finally {
            java.nio.file.Files.deleteIfExists(file);
            java.nio.file.Files.deleteIfExists(file.resolveSibling(file.getFileName() + "-wal"));
            java.nio.file.Files.deleteIfExists(file.resolveSibling(file.getFileName() + "-shm"));
        }
    }
}
