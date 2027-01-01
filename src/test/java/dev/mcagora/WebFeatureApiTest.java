package dev.mcagora;

import dev.mcagora.web.WebWriteAudit;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 0.6.0 网页新功能的源码契约守卫：新路由、公会升/降职/退会动作、
 * 新写接口纳入 WEB_EXEC 审计、背包接口必须在线且走 WebInventoryBridge。
 * （纯源码扫描，不替代真实服务器运行时验证。）
 */
class WebFeatureApiTest {

    private static String src() throws Exception {
        return Files.readString(
                Path.of("src", "main", "java", "dev", "mcagora", "web", "PluginWebApi.java"),
                StandardCharsets.UTF_8);
    }

    @Test
    void exposesNewRoutes() throws Exception {
        String s = src();
        assertTrue(s.contains("case \"/api/guild\" -> guildInfo"));
        assertTrue(s.contains("case \"/api/daily\" -> dailyInfo"));
        assertTrue(s.contains("case \"/api/daily/checkin\" -> dailyCheckin"));
        assertTrue(s.contains("case \"/api/mail\" -> mailInfo"));
        assertTrue(s.contains("case \"/api/mail/claim\" -> mailClaim"));
        assertTrue(s.contains("case \"/api/inventory\" -> inventoryInfo"));
        assertTrue(s.contains("case \"/api/market/list\" -> marketListCreate"));
        assertTrue(s.contains("case \"/api/shop/sell\" -> shopSell"));
    }

    @Test
    void guildExecuteSupportsRoleChanges() throws Exception {
        String s = src();
        int at = s.indexOf("private void guildExecute(");
        assertTrue(at >= 0, "guildExecute 应存在");
        int end = s.indexOf("private void auditWebExec(", at);
        assertTrue(end > at, "auditWebExec 应在 guildExecute 之后");
        String body = s.substring(at, end);
        assertTrue(body.contains("case \"promote\""));
        assertTrue(body.contains("case \"demote\""));
        assertTrue(body.contains("case \"leave\""));
        assertTrue(body.contains("plugin.guilds().promote("));
        assertTrue(body.contains("plugin.guilds().demote("));
        assertTrue(body.contains("plugin.guilds().leave("));
    }

    @Test
    void newWritesAreAudited() {
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/daily/checkin"));
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/mail/claim"));
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/market/list"));
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/shop/sell"));
        assertFalse(WebWriteAudit.shouldAudit("GET", "/api/daily"), "GET 不审计");
        assertFalse(WebWriteAudit.shouldAudit("GET", "/api/mail"), "GET 不审计");
    }

    @Test
    void inventoryEndpointIsOnlineGatedAndUsesBridge() throws Exception {
        String s = src();
        int at = s.indexOf("private void inventoryInfo(");
        assertTrue(at >= 0, "inventoryInfo 应存在");
        int end = s.indexOf("private void marketListCreate(", at);
        assertTrue(end > at);
        String body = s.substring(at, end);
        assertTrue(body.contains("!p.isOnline()") && body.contains("p.hasPermission("), "背包快照前核对在线状态和权限");
        assertFalse(s.contains(".get(3,"), "背包流程不能因入口阻塞等待超时而截断后续结算");
        assertTrue(body.contains("inventory.snapshot(p)"), "背包快照应走 WebInventoryBridge");
    }
}
