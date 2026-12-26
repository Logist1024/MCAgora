package dev.mcagora.web;

import com.google.gson.JsonObject;

/**
 * 网页写操作的审计策略（2026-12-24 修复 WEB_EXEC 断点）。
 *
 * <p>只审计“真正执行并成功”的写请求：
 * <ul>
 *   <li>{@code /api/guild/execute}、{@code /api/land/execute}、{@code /api/market/execute}：消费确认令牌并执行；</li>
 *   <li>{@code /api/shop/buy}：商店/特殊物品直购（浏览器 confirm，无服务端确认令牌）；</li>
 *   <li>preview 不审计；失败/被拒请求不审计（业务失败由各领域审计或日志负责）。</li>
 * </ul>
 * 本类为纯函数，便于单测；持久化由 {@code PluginWebApi.auditWebExec} 在响应成功后完成。</p>
 */
public final class WebWriteAudit {

    private WebWriteAudit() {}

    /** 是否为需要写 WEB_EXEC 的成功写请求。 */
    public static boolean shouldAudit(String method, String path) {
        if (!"POST".equals(method) || path == null) return false;
        return path.equals("/api/shop/buy")
                || path.equals("/api/shop/sell")
                || path.equals("/api/market/list")
                || path.equals("/api/daily/checkin")
                || path.equals("/api/mail/claim")
                || path.equals("/api/guild/execute")
                || path.equals("/api/land/execute")
                || path.equals("/api/market/execute");
    }

    /** 审计 detail（不包含 confirmToken 等秘密；只记录动作与业务参数摘要）。 */
    public static String detail(String path, JsonObject body) {
        JsonObject b = body == null ? new JsonObject() : body;
        String action = str(b, "action");
        return switch (path == null ? "" : path) {
            case "/api/guild/execute" -> "guild:" + action + guildDetail(action, b);
            case "/api/land/execute" -> "land:" + action + " cx=" + str(b, "cx")
                    + " cz=" + str(b, "cz") + (b.has("days") ? " days=" + str(b, "days") : "")
                    + (b.has("premium") ? " premium=" + str(b, "premium") : "")
                    + ("auto".equals(action) && b.has("on") ? " on=" + str(b, "on") : "");
            case "/api/market/execute" -> "market:" + action + " id=" + str(b, "id");
            case "/api/shop/buy" -> "shop:buy item=" + str(b, "item")
                    + " qty=" + shopQty(b);
            case "/api/shop/sell" -> "shop:sell item=" + str(b, "item")
                    + " qty=" + str(b, "qty");
            case "/api/market/list" -> "market:list slot=" + str(b, "slot")
                    + " qty=" + str(b, "qty") + " unit=" + str(b, "unitPrice");
            case "/api/daily/checkin" -> "daily:checkin";
            case "/api/mail/claim" -> "mail:claim " + (b.has("all") && b.get("all").isJsonPrimitive()
                    && b.get("all").getAsBoolean() ? "all" : "id=" + str(b, "id"));
            default -> path == null ? "?" : path;
        };
    }

    private static String guildDetail(String action, JsonObject b) {
        return switch (action) {
            case "deposit" -> " amount=" + str(b, "amount");
            case "fee" -> " target=" + str(b, "target") + " permille=" + str(b, "permille");
            case "kick", "transfer", "invite", "promote", "demote" -> " player=" + str(b, "player");
            case "leave" -> "";
            case "dissolve" -> "";
            default -> "";
        };
    }

    /** 与 PluginWebApi.shopBuy 的 1..512 夹取一致，审计记录“生效后”的数量。 */
    private static String shopQty(JsonObject b) {
        int q;
        try {
            q = b.has("qty") && b.get("qty").isJsonPrimitive()
                    ? Integer.parseInt(b.get("qty").getAsString().trim()) : 1;
        } catch (NumberFormatException e) {
            q = 1;
        }
        return String.valueOf(Math.max(1, Math.min(512, q)));
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }
}
