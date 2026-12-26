package dev.mcagora;

import dev.mcagora.land.LandRules;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 0.6.1 / D-049：出生点保护扩展（纯函数 + 源码契约）、/land tp 归属校验、
 * 解散收回领地通知派发。纯 JVM 测试，不替代真实客户端交互。
 */
class LandProtectionContractTest {

    private static LandRules rules(int protectRadius) {
        return new LandRules("world", 0, 0, protectRadius, 128, 500, 1500, 0, 0, 30, 3, true, 3, true);
    }

    @Test
    void spawnZonePureFunction() {
        LandRules r = rules(16);
        assertTrue(r.inSpawnProtect(0.5, 0.5), "出生点中心在保护圈内");
        assertTrue(r.inSpawnProtect(15.0, 0.5), "半径内");
        assertFalse(r.inSpawnProtect(16.5, 0.5), "半径外");
        assertFalse(r.inSpawnProtect(100, 100));
        assertFalse(rules(0).inSpawnProtect(0.5, 0.5), "半径 0 视为关闭");
    }

    @Test
    void listenerCoversSpawnZoneForBucketExplosionIgniteHanging() throws Exception {
        String s = Files.readString(Path.of("src/main/java/dev/mcagora/land/LandListener.java"),
                StandardCharsets.UTF_8);
        // 桶、爆炸、点燃、悬挂处理器里都要有 spawn 判定
        assertTrue(s.contains("onBucketEmpty") && s.contains("onBucketFill"));
        assertTrue(s.contains("inSpawnZone(b.getLocation())"), "爆炸应清理出生点区块");
        assertTrue(s.contains("onHangingDamage"), "非玩家来源的悬挂物破坏应被保护");
        assertTrue(s.split("inSpawnProtect\\(", -1).length - 1 >= 6,
                "破坏/放置/桶/悬挂/点燃等应调用 inSpawnProtect");
    }

    @Test
    void landTpRequiresOwnership() throws Exception {
        String cmd = Files.readString(Path.of("src/main/java/dev/mcagora/command/LandCommand.java"),
                StandardCharsets.UTF_8);
        assertTrue(cmd.contains("tpAllowed("), "命令 tp 应有归属校验");
        assertTrue(cmd.contains("land.not-owner"));
        assertTrue(cmd.contains("land.tp-premium-no-entry"));
        String web = Files.readString(Path.of("src/main/java/dev/mcagora/web/PluginWebApi.java"),
                StandardCharsets.UTF_8);
        assertTrue(web.contains("land.tp-premium-no-entry"), "网页 tp 应校验高级区块");
    }

    @Test
    void dissolveDispatchesReleaseNoticesToMembers() throws Exception {
        String land = Files.readString(Path.of("src/main/java/dev/mcagora/land/LandService.java"),
                StandardCharsets.UTF_8);
        assertTrue(land.contains("releaseByGuildDetailed"));
        assertTrue(land.contains("record ReleaseOutcome"));
        String notifier = Files.readString(Path.of("src/main/java/dev/mcagora/land/LandNotifier.java"),
                StandardCharsets.UTF_8);
        assertTrue(notifier.contains("dispatchTo"));
        String web = Files.readString(Path.of("src/main/java/dev/mcagora/web/PluginWebApi.java"),
                StandardCharsets.UTF_8);
        assertTrue(web.contains("LandNotifier.dispatchTo"));
    }
}
