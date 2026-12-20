package dev.mcagora;

import dev.mcagora.land.GridMath;
import dev.mcagora.land.LandNotifier;
import dev.mcagora.land.LandService;
import dev.mcagora.land.LeaseView;
import dev.mcagora.support.MessageTemplates;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 领地通知渲染回归（人工进服实测暴露：四类通知在聊天栏全部显示为 "null"——
 * 通知 kind 以 "前缀:地块" 编码，原实现拿完整 kind 与前缀常量 switch，永远落到默认分支）。
 * 约束：按前缀匹配种类；实参个数等于模板占位符个数；释放通知不依赖租约快照。
 */
class LandNotifierRenderTest {

    private static final int PLOT = GridMath.plotId(6, 2);

    private static LeaseView lease(boolean autoRenew, String graceUntil) {
        return new LeaseView(PLOT, 6, 2, 1, LeaseView.TIER_NORMAL, autoRenew,
                "2026-12-20", graceUntil, LeaseView.ACTIVE, "2026-12-19", 0L);
    }

    @Test
    void kindBaseStripsPlotId() {
        assertEquals(LandService.NOTIFY_RELEASE, LandNotifier.kindBase("LAND_RELEASE:130"));
        assertEquals("LAND_X", LandNotifier.kindBase("LAND_X"));
    }

    @Test
    void everyNoticeKindRendersWithArgsMatchingItsTemplate() throws IOException {
        assertRenders(LandService.NOTIFY_EXPIRE_2, lease(true, null), 3,
                "land.notify-expire-auto", 5);
        assertRenders(LandService.NOTIFY_EXPIRE_1, lease(false, null), 0,
                "land.notify-expire-manual", 4);
        assertRenders(LandService.NOTIFY_GRACE, lease(true, "2026-12-21"), 0,
                "land.notify-grace", 3);
        // 手动模式进入宽限期：不能提示"每日自动重试扣费"（不会自动扣费）
        assertRenders(LandService.NOTIFY_GRACE, lease(false, "2026-12-21"), 0,
                "land.notify-grace-manual", 3);
        // 释放通知：租约行可能已删除（快照为 null）也必须能渲染
        assertRenders(LandService.NOTIFY_RELEASE, lease(true, null), 0, "land.notify-release", 2);
        assertRenders(LandService.NOTIFY_RELEASE, null, 0, "land.notify-release", 2);
    }

    @Test
    void coordinatesComeFromPlotIdInTemplateOrder() {
        LandNotifier.Rendered release = LandNotifier.renderNotice(
                LandService.NOTIFY_RELEASE + PLOT, PLOT, null, 0);
        assertNotNull(release);
        assertEquals(List.of(6, 2), release.args());

        LandNotifier.Rendered manual = LandNotifier.renderNotice(
                LandService.NOTIFY_GRACE + PLOT, PLOT, lease(false, "2026-12-21"), 0);
        assertEquals(List.of(6, 2, "2026-12-21"), manual.args());
    }

    @Test
    void unknownKindOrMissingSnapshotRendersNothing() {
        assertNull(LandNotifier.renderNotice("LAND_WHATEVER:" + PLOT, PLOT, lease(true, null), 3));
        assertNull(LandNotifier.renderNotice(LandService.NOTIFY_GRACE + PLOT, PLOT, null, 0));
        assertNull(LandNotifier.renderNotice(LandService.NOTIFY_EXPIRE_1 + PLOT, PLOT, null, 0));
        assertNull(LandNotifier.renderNotice(LandService.NOTIFY_RELEASE + PLOT, -1, null, 0));
    }

    private static void assertRenders(String kindPrefix, LeaseView lease, long sustain,
                                      String expectedKey, int expectedArgs) throws IOException {
        LandNotifier.Rendered r = LandNotifier.renderNotice(kindPrefix + PLOT, PLOT, lease, sustain);
        assertNotNull(r, "通知未渲染（kind 匹配失败时玩家会收到 null）：" + kindPrefix + PLOT);
        assertEquals(expectedKey, r.key());
        assertEquals(expectedArgs, r.args().size(), "实参个数应与模板占位符一致：" + r.key());
        assertEquals(expectedArgs, MessageTemplates.placeholders(r.key()), "模板占位符个数：" + r.key());
    }
}
