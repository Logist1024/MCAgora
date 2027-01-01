package dev.mcagora;

import com.google.gson.JsonObject;
import dev.mcagora.web.WebWriteAudit;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-24 审计修复回归：生产 PluginWebApi 必须对成功的 execute / shop buy 写 WEB_EXEC，
 * preview 与失败请求不写；detail 不包含 confirmToken。
 */
class WebWriteAuditTest {

    @Test
    void onlyExecutedWritesAreAudited() {
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/guild/execute"));
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/land/execute"));
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/market/execute"));
        assertTrue(WebWriteAudit.shouldAudit("POST", "/api/shop/buy"));
        assertFalse(WebWriteAudit.shouldAudit("POST", "/api/guild/preview"));
        assertFalse(WebWriteAudit.shouldAudit("POST", "/api/land/preview"));
        assertFalse(WebWriteAudit.shouldAudit("POST", "/api/market/preview"));
        assertFalse(WebWriteAudit.shouldAudit("GET", "/api/overview"));
    }

    @Test
    void detailSummarizesActionWithoutSecrets() {
        JsonObject body = new JsonObject();
        body.addProperty("action", "deposit");
        body.addProperty("amount", "50.00");
        body.addProperty("confirmToken", "secret-token");
        String detail = WebWriteAudit.detail("/api/guild/execute", body);
        assertTrue(detail.contains("guild:deposit"));
        assertTrue(detail.contains("50.00"));
        assertFalse(detail.contains("secret-token"), "审计 detail 不得写入确认令牌");

        JsonObject land = new JsonObject();
        land.addProperty("action", "rent");
        land.addProperty("cx", "43");
        land.addProperty("cz", "-21");
        land.addProperty("days", "7");
        land.addProperty("premium", "true");
        String landDetail = WebWriteAudit.detail("/api/land/execute", land);
        assertTrue(landDetail.contains("land:rent"));
        assertTrue(landDetail.contains("cx=43"));
        assertTrue(landDetail.contains("premium=true"));

        JsonObject auto = new JsonObject();
        auto.addProperty("action", "auto");
        auto.addProperty("cx", "43");
        auto.addProperty("cz", "-21");
        auto.addProperty("on", "off");
        assertTrue(WebWriteAudit.detail("/api/land/execute", auto).contains("on=off"),
                "自动续费审计应能区分开/关");

        JsonObject shop = new JsonObject();
        shop.addProperty("item", "dragon-egg-replica");
        shop.addProperty("qty", "512");
        shop.addProperty("operationId", "test-id");
        assertTrue(WebWriteAudit.detail("/api/shop/buy", shop).contains("qty=512 op=test-id"),
                "审计与成功成交的数量和操作号应一致，越界输入不再夹取成交");
    }

    @Test
    void productionApiActuallyCallsAuditOnSuccessfulWrites() throws Exception {
        String src = Files.readString(Path.of("src/main/java/dev/mcagora/web/PluginWebApi.java"),
                StandardCharsets.UTF_8);
        assertTrue(src.contains("WebWriteAudit.shouldAudit(method, path)"),
                "PluginWebApi 必须用 WebWriteAudit 判定审计范围");
        assertTrue(src.contains("auditWebExec(player, WebWriteAudit.detail(path, body), now)"),
                "PluginWebApi 成功响应包装器必须调用 auditWebExec");
        // auditWebExec 必须被真正调用：源码中至少出现 2 次（1 次定义 + 至少 1 次调用）
        int occurrences = src.split("auditWebExec\\(", -1).length - 1;
        assertTrue(occurrences >= 2, "auditWebExec 不能只是死方法");
    }
}
