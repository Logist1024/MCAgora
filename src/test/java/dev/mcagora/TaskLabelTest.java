package dev.mcagora;

import dev.mcagora.market.MarketRules;
import dev.mcagora.support.MessageTemplates;
import dev.mcagora.task.TaskService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 界面/提示上的数值跟随配置（D-035）：任务界面原先写死"+50""10 金币/30 分钟""连签第 7 天 100 金币"，
 * 改了 config.yml 界面不变。约束：界面文案由纯函数按配置生成，界面源码里不再出现这些写死的数字。
 */
class TaskLabelTest {

    @Test
    void labelsFollowTheGivenConfigValues() {
        assertEquals("采集 32 个方块", TaskService.taskLabel("GATHER", 32));
        assertEquals("击杀 5 只怪物", TaskService.taskLabel("KILL", 5));
        assertEquals("完成 3 笔市场交易", TaskService.taskLabel("TRADE", 3));
        assertEquals("&7在线奖励 &e25.00 金币/45 分钟 &7（日上限 100.00）",
                TaskService.onlineRewardLabel(2500, 2700, 10000));
        assertEquals("&a全部完成！已获 &e+123.45 &a加成", TaskService.allDoneLabel(12345));
        assertEquals("&e每日签到 &7（连签第 3 天 50.00 金币）", TaskService.checkinLabel(3, 5000));
    }

    @Test
    void defaultConfigStillShowsTheDesignValues() {
        MarketRules r = MarketRules.defaults();
        assertEquals("&7在线奖励 &e10.00 金币/30 分钟 &7（日上限 80.00）",
                TaskService.onlineRewardLabel(r.onlineRewardCents(), r.onlineIntervalSeconds(),
                        r.onlineDailyCapCents()));
        assertEquals("&a全部完成！已获 &e+50.00 &a加成", TaskService.allDoneLabel(r.bonusAllCents()));
        assertEquals("&e每日签到 &7（连签第 7 天 100.00 金币）",
                TaskService.checkinLabel(r.checkinStreakDays(), r.checkinStreakCents()));
    }

    @Test
    void guiAndCheckinMessageHaveNoHardcodedNumbers() throws IOException {
        String gui = Files.readString(Path.of(
                "src", "main", "java", "dev", "mcagora", "gui", "TasksGui.java"));
        // 反向自检：界面四处文案确实都经文案函数取值
        for (String call : List.of(
                "TaskService.checkinLabel(rules.checkinStreakDays(), rules.checkinStreakCents())",
                "TaskService.onlineRewardLabel(rules.onlineRewardCents(),",
                "rules.onlineIntervalSeconds(), rules.onlineDailyCapCents()))",
                "TaskService.taskLabel(task.type(), task.target())",
                "TaskService.allDoneLabel(rules.bonusAllCents())")) {
            assertTrue(gui.contains(call), "任务界面应通过文案函数取值：" + call);
        }
        for (String hard : List.of("+50", "100 金币", "第 7 天", "30 分钟", "80.00", "10.00 金币")) {
            assertFalse(gui.contains(hard), "任务界面写死了数值：" + hard);
        }
        // 签到成功提示：连签天数与奖励走占位符，实参读配置
        String cmd = Files.readString(Path.of(
                "src", "main", "java", "dev", "mcagora", "command", "DailyCommand.java"));
        assertTrue(cmd.contains("plugin.messages().send(player, \"daily.checkin-ok\","));
        assertTrue(cmd.contains("rules.checkinStreakDays(), Money.format(rules.checkinStreakCents())"),
                "签到提示的连签天数/奖励应读配置");
        assertEquals(4, MessageTemplates.placeholders("daily.checkin-ok"));
        assertFalse(MessageTemplates.template("daily.checkin-ok").contains("第 7 天"),
                "签到文案仍写死设计值");
    }
}
