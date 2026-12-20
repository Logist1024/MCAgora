package dev.mcagora;

import dev.mcagora.land.ChunkMath;
import dev.mcagora.land.LandService;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 决策 D-040：出生点双圈——16~128 格禁止租地（区块矩形到出生点最近距离 &lt; 128 拒绝），128 格外可租。 */
class LandSpawnTest {

    private static final long NOW = TestEnv.millis("2026-12-10T12:00");

    private int setupGuild(TestEnv env) throws Exception {
        env.seed(TestEnv.uuid(1), "leader", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
        env.addFunds(TestEnv.uuid(1), 1_000_000);
        TestEnv.awaitOk(env.guilds.donate(g.value.id(), TestEnv.uuid(1), 1_000_000, 0));
        return g.value.id();
    }

    @Test
    void chunkDistanceToSpawn() {
        assertEquals(0.0, LandService.chunkDistanceTo(0, 0, 0, 0), 1e-9);
        assertEquals(1.0, LandService.chunkDistanceTo(0, 0, 16, 0), 1e-9); // x1=15，点 16 距 1
        // 区块 (2,2)：矩形 [32,47]×[32,47]，到原点最近 (32,32)，距离 ≈ 45.25
        assertEquals(Math.sqrt(32 * 32 + 32 * 32), LandService.chunkDistanceTo(2, 2, 0, 0), 1e-6);
    }

    @Test
    void rentForbiddenInsideSpawnCircleAllowedOutside() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            int gid = setupGuild(env);
            // 出生点半径 128：区块 (5,5) 最近点 (80,80) 距离 113 < 128 → 禁租
            assertEquals("land.too-close-spawn",
                    env.land.rent(gid, TestEnv.uuid(1), 5, 5, 1, false, NOW)
                            .get(5, TimeUnit.SECONDS).code);
            // 出生点所在区块也禁租
            assertEquals("land.too-close-spawn",
                    env.land.rent(gid, TestEnv.uuid(1), 0, 0, 1, false, NOW)
                            .get(5, TimeUnit.SECONDS).code);
            // 区块 (6,6) 最近点 (96,96) 距离 ≈135.8 > 128 → 可租
            TestEnv.awaitOk(env.land.rent(gid, TestEnv.uuid(1), 6, 6, 1, false, NOW));
            // 远离出生点当然可租
            TestEnv.awaitOk(env.land.rent(gid, TestEnv.uuid(1), 100, 100, 1, false, NOW));
            assertTrue(env.land.lease(ChunkMath.keyOf(6, 6)) != null);
            assertTrue(env.land.lease(ChunkMath.keyOf(100, 100)) != null);
        }
    }
}
