package dev.mcagora;

import dev.mcagora.support.MessageTemplates;
import dev.mcagora.support.TestEnv;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Money;
import dev.mcagora.util.RichText;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 任务完成提示（D-034）：原先任务完成没有任何提示，玩家只能打开界面才知道。
 * 约束：进度落库的结果带回"刚完成的任务 + 本次发的加成"，各只报一次；
 * 三条触发路径（采集/击杀落库、市场成交、网页端成交）都真的把提示发给玩家。
 */
class TaskOutcomeTest {

    private static final long DAY1 = TestEnv.millis("2026-12-20T12:00");
    private static final long DAY1_LATER = TestEnv.millis("2026-12-20T18:00");

    private static TaskService.FlushOutcome flush(TestEnv env, UUID u, String type, int delta, long now)
            throws Exception {
        var r = env.tasks.flushProgress(u, type, delta, now).get(10, TimeUnit.SECONDS);
        if (!r.ok) throw new AssertionError("job failed: " + r);
        return r.value;
    }

    private static TaskService.TradeOutcome trade(TestEnv env, UUID buyer, UUID seller, long now) throws Exception {
        return env.queue.joinNow(conn -> dev.mcagora.util.Result.success(
                TaskService.progressTrade(conn, buyer, seller, now, env.marketRules, TestEnv.ZONE))).value;
    }

    private static String source(String file) throws IOException {
        return Files.readString(Path.of("src", "main", "java", "dev", "mcagora", file));
    }

    @Test
    void flushReportsTaskJustCompletedOnlyOnce() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            int target = env.marketRules.gatherTarget();
            // 没完成：没有可提示的内容
            assertTrue(flush(env, u, "GATHER", target - 1, DAY1).done().nothing());
            // 刚好完成：报这一条
            TaskService.FlushOutcome done = flush(env, u, "GATHER", 1, DAY1_LATER);
            assertEquals(1, done.done().tasks().size());
            TaskService.TaskDone d = done.done().tasks().get(0);
            assertEquals("GATHER", d.type());
            assertEquals(target, d.target());
            assertEquals(3000, d.rewardCents());
            assertEquals(0, done.done().bonusCents());
            assertEquals(3000, done.balanceCents());
            // 已完成后再推进：不再报（奖励也只发一次）
            assertTrue(flush(env, u, "GATHER", 10, DAY1_LATER).done().nothing());
            assertEquals(3000, env.balanceOf(u));
        }
    }

    @Test
    void flushReportsAllDoneBonusWithTheLastTask() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID u = TestEnv.uuid(1);
            env.seed(u, "p", 0);
            // 前两格完成：各自报一条任务，没有加成
            assertEquals(0, flush(env, u, "GATHER", env.marketRules.gatherTarget(), DAY1).done().bonusCents());
            assertEquals(0, flush(env, u, "KILL", env.marketRules.killTarget(), DAY1).done().bonusCents());
            // 第三格完成：这一条任务 + 加成一起报
            TaskService.FlushOutcome last = flush(env, u, "TRADE", env.marketRules.tradeTarget(), DAY1);
            assertEquals(1, last.done().tasks().size());
            assertEquals("TRADE", last.done().tasks().get(0).type());
            assertEquals(env.marketRules.bonusAllCents(), last.done().bonusCents());
            // 加成只报一次
            assertTrue(flush(env, u, "TRADE", 5, DAY1_LATER).done().nothing());
        }
    }

    @Test
    void tradeReportsBuyerAndSellerSides() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            UUID a = TestEnv.uuid(1), b = TestEnv.uuid(2);
            env.seed(a, "a", 0);
            env.seed(b, "b", 0);
            TaskService.TradeOutcome out = trade(env, a, b, DAY1);
            assertEquals(1, out.buyer().tasks().size());
            assertEquals(1, out.seller().tasks().size());
            assertEquals("TRADE", out.buyer().tasks().get(0).type());
            assertEquals("TRADE", out.seller().tasks().get(0).type());
            assertEquals(env.marketRules.rewardTradeCents(), out.buyer().tasks().get(0).rewardCents());
            assertEquals(env.marketRules.rewardTradeCents(), out.seller().tasks().get(0).rewardCents());
            // 双方都还有别的任务没做：没有加成
            assertEquals(0, out.buyer().bonusCents());
            assertEquals(0, out.seller().bonusCents());
            // 同一对手方当日只计一次：第二笔双方都无事可报；自成交不计
            TaskService.TradeOutcome again = trade(env, a, b, DAY1_LATER);
            assertTrue(again.buyer().nothing() && again.seller().nothing());
            TaskService.TradeOutcome self = trade(env, a, a, DAY1_LATER);
            assertTrue(self.buyer().nothing() && self.seller().nothing());
        }
    }

    @Test
    void doneMessagesRenderTaskAndReward() throws Exception {
        String done = RichText.fill(MessageTemplates.template("tasks.done"),
                new Object[]{TaskService.taskLabel("GATHER", 64), Money.format(3000)}, 0, 2);
        assertEquals("&a任务完成：采集 64 个方块 &a，奖励 &e30.00 金币&a已入账。", done);
        String bonus = RichText.fill(MessageTemplates.template("tasks.all-done"),
                new Object[]{Money.format(5000)}, 0, 1);
        assertEquals("&6今日任务全部完成！额外奖励 &e50.00 金币&a已入账。", bonus);
    }

    /** 三条触发路径都发提示；成交结果带上双方的任务进度。 */
    @Test
    void everyTriggerPathTellsThePlayer() throws IOException {
        String listener = source("listener/TaskProgressListener.java");
        int flush = listener.indexOf("public void flush()");
        int tellIfDone = listener.indexOf("private void tellIfDone(");
        int tell = listener.indexOf("public void tellOutcome(");
        assertTrue(flush >= 0 && tellIfDone > flush && tell > tellIfDone, "扫描器自检失败：监听器结构已变");
        // 采集、击杀两条进度落库后各自带结果去发提示
        String flushBody = listener.substring(flush, tellIfDone);
        assertTrue(flushBody.contains(
                "tellIfDone(uuid, plugin.tasks().flushProgress(uuid, TaskService.TYPE_GATHER"));
        assertTrue(flushBody.contains(
                "tellIfDone(uuid, plugin.tasks().flushProgress(uuid, TaskService.TYPE_KILL"));
        assertTrue(listener.substring(tellIfDone, tell).contains("tellOutcome(uuid, r.value.done())"));
        // 提示内容：每个刚完成的任务一条，加成一条
        String tellBody = listener.substring(tell);
        assertTrue(tellBody.contains(
                "plugin.messages().send(p, \"tasks.done\", TaskService.taskLabel(d.type(), d.target())"));
        assertTrue(tellBody.contains("plugin.messages().send(p, \"tasks.all-done\""));

        // 市场成交：买家 + 在线卖家
        String market = source("command/MarketCommand.java");
        assertTrue(market.contains("tellOutcome(player.getUniqueId(), b.buyerTasks())"));
        assertTrue(market.contains("tellOutcome(seller.getUniqueId(), b.sellerTasks())"));
        // 网页端成交同样提示
        String web = source("web/PluginWebApi.java");
        assertTrue(web.contains("tellOutcome(p, b.buyerTasks())"));
        assertTrue(web.contains("tellOutcome(seller.getUniqueId(), b.sellerTasks())"));
        // 成交结果带上双方的任务进度
        String service = source("market/MarketService.java");
        assertTrue(service.contains("tradeTasks.buyer()") && service.contains("tradeTasks.seller()"));
    }
}
