package dev.mcagora;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 决策 D-045：/api/land 返回结构（玩家位置、已租区块全量、出生点双圈、价格配置）与
 * 区块坐标（cx/cz）驱动的 preview/execute（含 unrent）—— 以源码扫描固化契约，防止回退到网格模型。
 */
class LandApiStructureTest {

    private static String source() throws Exception {
        return Files.readString(Path.of("src", "main", "java", "dev", "mcagora", "web", "PluginWebApi.java"));
    }

    @Test
    void landApiExposesNewStructure() throws Exception {
        String src = source();
        int at = src.indexOf("private void landInfo(");
        assertTrue(at >= 0, "landInfo 方法应存在");
        String body = src.substring(at, src.indexOf("private void shopCatalog(", at));
        assertTrue(body.contains("\"claims\""), "/api/land 应返回 claims（已租区块全量）");
        assertTrue(body.contains("\"spawn\""), "/api/land 应返回 spawn（出生点双圈）");
        assertTrue(body.contains("protectRadius"), "spawn 应含 protectRadius");
        assertTrue(body.contains("rentRadius"), "spawn 应含 rentRadius");
        assertTrue(body.contains("\"config\""), "/api/land 应返回 config（价格/上限）");
        assertTrue(body.contains("normalRent") && body.contains("premiumRent"),
                "config 应含普通/高级价格");
        assertTrue(body.contains("inWorld"), "player 应含 inWorld");
        assertTrue(body.contains("cx") && body.contains("cz"), "player/claims 应含区块坐标");
        assertFalse(body.contains("GridMath"), "不得再引用旧网格 GridMath");
    }

    @Test
    void landExecuteSupportsUnrentByChunk() throws Exception {
        String src = source();
        int at = src.indexOf("private void landExecute(");
        assertTrue(at >= 0);
        String body = src.substring(at, src.indexOf("// ---------- 商店", at));
        assertTrue(body.contains("case \"unrent\""), "landExecute 应支持 unrent");
        assertTrue(body.contains("ChunkMath.keyOf"), "renew/auto/unrent 用区块 key");
        assertTrue(body.contains("int cx = intv(body, \"cx\")"), "rent 用区块坐标 cx/cz");
    }
}
