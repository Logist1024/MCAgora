package dev.mcagora;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.mcagora.support.TestEnv;
import dev.mcagora.web.TokenService;
import dev.mcagora.web.WebServer;
import dev.mcagora.web.WebSupport;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §11.6/任务书门禁：HTTP 层端到端——测试内起服务（随机本机端口），
 * 用真实 HTTP 请求走完 登录→读→写（两步确认）→核对库内数据与审计；
 * 未登录访问被拒；CSRF 拦截；请求体大小上限。
 */
class WebE2eTest {

    private static final Gson GSON = new Gson();
    private static final long NOW = System.currentTimeMillis();

    /** 测试 API：与 PluginWebApi 同构（登录走真实 TokenService，写操作走真实队列事务）。 */
    private static final class TestApi implements WebServer.WebApi {
        final TokenService tokens;
        final TestEnv env;
        final WebSupport.ConfirmTokens confirms = new WebSupport.ConfirmTokens(60_000L);

        TestApi(TokenService tokens, TestEnv env) {
            this.tokens = tokens;
            this.env = env;
        }

        @Override
        public void handle(WebServer.Request req, BiConsumer<Integer, String> respond) {
            long now = req.now();
            switch (req.kind()) {
                case "LOGIN" -> tokens.verify(req.token(), now)
                        .whenComplete((uuid, t) -> {
                            if (uuid == null) {
                                respond.accept(401, "{\"ok\":false,\"error\":\"bad-token\"}");
                                return;
                            }
                            JsonObject out = new JsonObject();
                            out.addProperty("ok", true);
                            out.addProperty("uuid", uuid.toString());
                            out.addProperty("name", "tester");
                            respond.accept(200, GSON.toJson(out));
                        });
                case "LOGOUT" -> respond.accept(200, "{\"ok\":true}");
                default -> dispatch(req, respond);
            }
        }

        private void dispatch(WebServer.Request req, BiConsumer<Integer, String> respond) {
            JsonObject body = req.bodyJson() == null || req.bodyJson().isEmpty()
                    ? new JsonObject() : GSON.fromJson(req.bodyJson(), JsonObject.class);
            switch (req.path()) {
                case "/api/me" -> respond.accept(200,
                        "{\"ok\":true,\"name\":\"tester\",\"balance\":0}");
                case "/api/overview" -> {
                    long fund = env.cache.guild(1) == null ? 0 : env.cache.guild(1).fundCents();
                    respond.accept(200, "{\"ok\":true,\"fund\":" + fund + "}");
                }
                case "/api/guild/preview" -> {
                    String hash = hashWithoutToken(req.player(), body);
                    String token = confirms.issue(req.player(), "guild:deposit", hash, req.now());
                    respond.accept(200, "{\"ok\":true,\"confirmToken\":\"" + token
                            + "\",\"preview\":\"deposit\"}");
                }
                case "/api/guild/execute" -> {
                    String hash = hashWithoutToken(req.player(), body);
                    // 真实两步确认：一次性令牌校验（重放/伪造/过期均 400）
                    if (!confirms.consume(req.player(), "guild:deposit", hash,
                            body.has("confirmToken") ? body.get("confirmToken").getAsString() : null,
                            req.now())) {
                        respond.accept(400, "{\"ok\":false,\"error\":\"confirm-token\"}");
                        return;
                    }
                    UUID player = req.player();
                    env.guilds.donate(1, player, 5000, req.now()).whenComplete((r, t) -> {
                        if (r != null && r.ok) {
                            env.queue.submitTx(conn -> {
                                dev.mcagora.audit.AuditLog.write(conn, req.now(),
                                        "web:" + player, "WEB_EXEC", 5000L, "guild:1",
                                        "deposit=50.00");
                                return dev.mcagora.util.Result.success(null);
                            }).whenComplete((r2, t2) ->
                                    respond.accept(200, "{\"ok\":true,\"fund\":" +
                                            (env.cache.guild(1) == null ? 0 : env.cache.guild(1).fundCents()) + "}"));
                        } else {
                            respond.accept(400, "{\"ok\":false,\"error\":\"donate-failed:"
                                    + (r == null ? "null" : r.code) + "\"}");
                        }
                    });
                }
                default -> respond.accept(404, "{\"ok\":false,\"error\":\"not-found\"}");
            }
        }
    }

    /** payload 哈希（剔除 confirmToken，与 PluginWebApi 同基准）。 */
    private static String hashWithoutToken(UUID player, JsonObject body) {
        JsonObject copy = body.deepCopy();
        copy.remove("confirmToken");
        return TokenService.sha256Hex("guild:deposit|" + player + "|" + copy.toString());
    }

    private record Started(WebServer server, TokenService tokens) implements AutoCloseable {
        public String base() {
            return "http://127.0.0.1:" + server.port();
        }

        @Override
        public void close() {
            server.stop();
        }
    }

    private Started start(TestEnv env) throws Exception {
        TokenService tokens = new TokenService(env.queue, () -> 7L);
        WebServer server = WebServer.start("127.0.0.1", 0, new TestApi(tokens, env),
                new WebSupport.SessionManager(3_600_000L),
                new WebSupport.LoginRateLimiter(5, 600_000L, 900_000L),
                false, null, false, false, 65536);
        return new Started(server, tokens);
    }

    private HttpResponse<String> get(HttpClient client, String url, String cookie) throws Exception {
        var rb = HttpRequest.newBuilder(URI.create(url)).GET();
        if (cookie != null) rb.header("Cookie", cookie);
        return client.send(rb.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpClient client, String url, String json,
                                      String cookie, String csrf) throws Exception {
        var rb = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json");
        if (cookie != null) rb.header("Cookie", cookie);
        if (csrf != null) rb.header("X-CSRF-Token", csrf);
        return client.send(rb.POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void playerHubShipsOnlyTheSameOriginBuild() throws Exception {
        try (TestEnv env = TestEnv.create(); Started server = start(env)) {
            var client = HttpClient.newHttpClient();
            assertTrue(get(client, server.base() + "/", null).body().contains("/hub/index.html"));
            var html = get(client, server.base() + "/hub/index.html", null);
            assertEquals(200, html.statusCode());
            assertTrue(html.body().contains("./hub.js") && html.body().contains("./hub.css"));
            assertTrue(html.headers().firstValue("Content-Security-Policy").orElseThrow().contains("script-src 'self'"));
            var js = get(client, server.base() + "/hub/hub.js", null);
            assertTrue(js.headers().firstValue("Content-Type").orElseThrow().startsWith("application/javascript"));
            assertTrue(js.body().contains("/api/summary") && js.body().contains("/api/daily"));
            assertTrue(!js.body().contains("松露小筑") && !js.body().contains("/api/login"));
            assertEquals(200, get(client, server.base() + "/hub/hub.css", null).statusCode());
            assertEquals(404, get(client, server.base() + "/hub/sample.html", null).statusCode());
            assertEquals(401, get(client, server.base() + "/api/summary", null).statusCode());
        }
    }

    @Test
    void fullHttpFlowLoginReadWriteConfirm() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            // 建公会 + 会长大额充值 50.00 需要玩家余额
            env.seed(TestEnv.uuid(1), "tester", 0);
            env.addFunds(TestEnv.uuid(1), 10_000);
            TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
            try (Started s = start(env)) {
                HttpClient client = HttpClient.newHttpClient();
                // 1) 静态首页可达
                HttpResponse<String> page = get(client, s.base() + "/", null);
                assertEquals(200, page.statusCode());
                assertTrue(page.body().contains("McAgora"));
                // 2) 未登录访问 API → 401
                assertEquals(401, get(client, s.base() + "/api/overview", null).statusCode());
                // 3) 坏 token 登录 → 401
                assertEquals(401, post(client, s.base() + "/api/login",
                        "{\"token\":\"nope\"}", null, null).statusCode());
                // 4) 游戏内生成 token → 登录成功（HttpOnly Cookie + CSRF）
                String plain = s.tokens().create(TestEnv.uuid(1), "tester", NOW)
                        .get(5, TimeUnit.SECONDS);
                HttpResponse<String> login = post(client, s.base() + "/api/login",
                        "{\"token\":\"" + plain + "\"}", null, null);
                assertEquals(200, login.statusCode());
                JsonObject loginBody = GSON.fromJson(login.body(), JsonObject.class);
                assertTrue(loginBody.get("ok").getAsBoolean());
                String csrf = loginBody.get("csrf").getAsString();
                String setCookie = login.headers().firstValue("Set-Cookie").orElseThrow();
                String cookie = setCookie.split(";")[0];
                assertTrue(cookie.startsWith("MCAGORA_SESSION="));
                assertTrue(setCookie.contains("HttpOnly"), "Cookie 必须 HttpOnly");
                assertTrue(setCookie.contains("SameSite=Strict"));
                // 5) 读接口带会话 → 200
                assertEquals(200, get(client, s.base() + "/api/overview", cookie).statusCode());
                // 6) 写接口无 CSRF → 403
                assertEquals(403, post(client, s.base() + "/api/guild/execute",
                        "{\"action\":\"deposit\",\"amount\":\"50.00\"}", cookie, null).statusCode());
                // 7) 两步确认写：preview → execute → 库内资金池 +50.00 且审计留痕
                HttpResponse<String> preview = post(client, s.base() + "/api/guild/preview",
                        "{\"action\":\"deposit\",\"amount\":\"50.00\"}", cookie, csrf);
                assertEquals(200, preview.statusCode(), "preview 应成功，响应=" + preview.body());
                String confirmToken = GSON.fromJson(preview.body(), JsonObject.class)
                        .get("confirmToken").getAsString();
                HttpResponse<String> exec = post(client, s.base() + "/api/guild/execute",
                        "{\"action\":\"deposit\",\"amount\":\"50.00\",\"confirmToken\":\"" + confirmToken + "\"}",
                        cookie, csrf);
                assertEquals(200, exec.statusCode(), "execute 应成功，响应=" + exec.body());
                long fund = env.queue.joinNow(conn -> {
                    try (var st = conn.createStatement();
                         var rs = st.executeQuery("SELECT fund_cents FROM guilds WHERE id=1")) {
                        return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : -1L);
                    }
                }).value;
                assertEquals(5_000, fund, "网页存款 50.00 与游戏内同队列同事务落库");
                long webAudit = env.queue.joinNow(conn -> {
                    try (var st = conn.createStatement();
                         var rs = st.executeQuery(
                                 "SELECT COUNT(*) FROM audit_log WHERE action='WEB_EXEC'")) {
                        return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                    }
                }).value;
                assertEquals(1, webAudit, "网页发起的写操作写审计");
                long donateAudit = env.queue.joinNow(conn -> {
                    try (var st = conn.createStatement();
                         var rs = st.executeQuery(
                                 "SELECT COUNT(*) FROM audit_log WHERE action='FUND_DONATE'")) {
                        return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                    }
                }).value;
                assertEquals(1, donateAudit, "存款业务审计与游戏内共用同一动作");
                // 8) 确认令牌一次性：重放同一 confirmToken → 400
                assertEquals(400, post(client, s.base() + "/api/guild/execute",
                        "{\"action\":\"deposit\",\"amount\":\"50.00\",\"confirmToken\":\"" + confirmToken + "\"}",
                        cookie, csrf).statusCode());
                // 9) 请求体超限 → 413
                String big = "{\"token\":\"" + "x".repeat(70_000) + "\"}";
                assertEquals(413, post(client, s.base() + "/api/login", big, null, null)
                        .statusCode());
                // 10) 坏 token 登录失败被限流计数（5 次 → 429）
                for (int i = 0; i < 4; i++) {
                    post(client, s.base() + "/api/login", "{\"token\":\"bad\"}", null, null);
                }
                assertEquals(401, post(client, s.base() + "/api/login",
                        "{\"token\":\"bad\"}", null, null).statusCode());
                assertEquals(429, post(client, s.base() + "/api/login",
                        "{\"token\":\"bad\"}", null, null).statusCode(), "第 6 次尝试应命中锁定");
            }
        }
    }
}
