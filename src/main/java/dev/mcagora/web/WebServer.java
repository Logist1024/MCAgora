package dev.mcagora.web;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * 内嵌网页服务（§11.6，同 JVM）：com.sun.net.httpserver 零依赖实现。
 * 安全默认（§11.4/D-023）：默认只听 127.0.0.1；非本机地址必须开内嵌 TLS（PKCS12）
 * 或显式声明处于可信反向代理之后，或显式允许明文 HTTP，否则拒绝启动。
 * 会话 = HttpOnly+SameSite Cookie（HTTPS 加 Secure）；写接口校验 CSRF；
 * 基础安全响应头 + 请求体大小上限；登录限流在本层执行。
 *
 * HTTP 线程约定（§11.6）：不调用 Bukkit API、不阻塞主线程；API 层异步应答
 * （respond 可从写队列线程续接，HttpExchange 原生支持延迟响应）。
 */
public final class WebServer {

    /** 请求描述。 */
    public record Request(String kind, String token, UUID player, String method,
                          String path, String bodyJson, String ip, long now) {}

    /** API 层（解耦 Bukkit：测试可直接实现）。respond(status, json) 只允许调用一次，
     *  可在任何线程异步调用（例如写队列回调线程）。 */
    public interface WebApi {
        void handle(Request req, BiConsumer<Integer, String> respond);
    }

    private static final Gson GSON = new Gson();
    private static final List<String> LOOPBACK = List.of("127.0.0.1", "localhost", "::1");

    private final HttpServer server;
    private final ExecutorService workers;
    private final WebSupport.SessionManager sessions;
    private final WebSupport.LoginRateLimiter limiter;
    private final WebApi api;
    private final boolean https;
    private final int maxBodyBytes;
    private final String cookieSecurity;
    private volatile boolean trustProxyMode = false;

    private WebServer(HttpServer server, WebApi api, WebSupport.SessionManager sessions,
                      WebSupport.LoginRateLimiter limiter, boolean https, int maxBodyBytes) {
        this.server = server;
        this.api = api;
        this.sessions = sessions;
        this.limiter = limiter;
        this.https = https;
        this.maxBodyBytes = maxBodyBytes;
        this.cookieSecurity = https ? "; Secure" : "";
        server.createContext("/", this::handle);
        workers = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "McAgora-Web");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(workers);
    }

    /**
     * 启动（含监听地址安全规则校验，违反即抛 IllegalArgumentException 拒绝启动）。
     * tlsContext 为 javax.net.ssl.SSLContext（配置了内嵌 TLS 时），可为 null。
     */
    public static WebServer start(String bind, int port, WebApi api,
                                  WebSupport.SessionManager sessions,
                                  WebSupport.LoginRateLimiter limiter,
                                  boolean tlsEnabled, javax.net.ssl.SSLContext tlsContext,
                                  boolean trustProxy, boolean allowPlainHttp,
                                  int maxBodyBytes) throws IOException {
        validateBind(bind, tlsEnabled, trustProxy, allowPlainHttp);
        InetSocketAddress addr = new InetSocketAddress(bind, port);
        HttpServer server;
        boolean https = false;
        if (tlsEnabled && tlsContext != null) {
            var httpsServer = com.sun.net.httpserver.HttpsServer.create(addr, 0);
            httpsServer.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(tlsContext));
            server = httpsServer;
            https = true;
        } else {
            server = HttpServer.create(addr, 0);
        }
        WebServer ws = new WebServer(server, api, sessions, limiter, https, maxBodyBytes);
        ws.trustProxyMode = trustProxy;
        server.start();
        return ws;
    }

    /** §11.4/D-023：非本机监听必须 TLS / 可信反代 / 显式明文三选一，否则拒绝。 */
    public static void validateBind(String bind, boolean tlsEnabled, boolean trustProxy,
                                    boolean allowPlainHttp) {
        boolean loopback = LOOPBACK.contains(bind.toLowerCase(java.util.Locale.ROOT));
        if (loopback) return;
        if (tlsEnabled) return;
        if (trustProxy) return;
        if (allowPlainHttp) return;
        throw new IllegalArgumentException(
                "拒绝启动网页服务：监听非本机地址 " + bind + " 时必须开启内嵌 TLS(PKCS12) "
                        + "或声明处于可信反向代理之后（web.trust-proxy: true），"
                        + "或显式允许明文 HTTP（web.allow-plain-http: true，不推荐）");
    }

    public void stop() {
        server.stop(0);
        workers.shutdownNow();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    // ---------- 请求处理 ----------

    private void handle(HttpExchange ex) {
        AtomicBoolean done = new AtomicBoolean(false);
        try {
            long now = System.currentTimeMillis();
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            String ip = clientIp(ex);

            if (!path.startsWith("/api/")) {
                serveStatic(ex, path, done);
                return;
            }
            BiConsumer<Integer, String> respond = (status, json) -> {
                if (done.compareAndSet(false, true)) {
                    try {
                        // 慢客户端不能占住 SQLite 写队列或 Bukkit 主线程。
                        workers.execute(() -> {
                            try { respond(ex, status, json); }
                            catch (IOException disconnected) { ex.close(); }
                        });
                    } catch (RejectedExecutionException stopped) {
                        ex.close();
                    }
                }
            };
            switch (path) {
                case "/api/login" -> handleLogin(ex, ip, now, respond);
                case "/api/logout" -> handleLogout(ex, now, respond);
                default -> handleApi(ex, method, path, ip, now, respond);
            }
        } catch (Exception e) {
            if (done.compareAndSet(false, true)) {
                try {
                    respond(ex, 500, "{\"ok\":false,\"error\":\"internal\"}");
                } catch (IOException ignored) {
                    // 连接已断开
                }
            }
        }
    }

    private void handleLogin(HttpExchange ex, String ip, long now,
                             BiConsumer<Integer, String> respond) throws IOException {
        if (!"POST".equals(ex.getRequestMethod())) {
            respond.accept(405, "{\"ok\":false,\"error\":\"method\"}");
            return;
        }
        String body = readBody(ex, respond);
        if (body == null) return; // 超限已响应 413
        String token;
        try {
            JsonObject obj = GSON.fromJson(body, JsonObject.class);
            token = obj == null || obj.get("token") == null ? null
                    : obj.get("token").getAsString();
        } catch (Exception e) {
            token = null;
        }
        if (limiter.isLocked(ip, now)) {
            respond.accept(429, "{\"ok\":false,\"error\":\"locked\"}");
            return;
        }
        String tokenF = token;
        api.handle(new Request("LOGIN", tokenF, null, "POST", "/api/login", body, ip, now),
                (status, json) -> {
                    if (status == 200) {
                        limiter.clear(ip);
                        JsonObject parsed = GSON.fromJson(json, JsonObject.class);
                        UUID player = UUID.fromString(parsed.get("uuid").getAsString());
                        WebSupport.Session session = sessions.create(player, now);
                        JsonObject out = new JsonObject();
                        out.addProperty("ok", true);
                        out.addProperty("csrf", session.csrf);
                        out.addProperty("name", parsed.has("name") && !parsed.get("name").isJsonNull()
                                ? parsed.get("name").getAsString() : "?");
                        cookie(ex, "MCAGORA_SESSION=" + session.id
                                + "; Path=/; HttpOnly; SameSite=Strict" + cookieSecurity);
                        respond.accept(200, GSON.toJson(out));
                    } else {
                        limiter.recordFailure(ip, now);
                        respond.accept(status, json);
                    }
                });
    }

    private void handleLogout(HttpExchange ex, long now, BiConsumer<Integer, String> respond)
            throws IOException {
        UUID player = sessionPlayer(ex, now);
        if (player != null) {
            sessions.revokeAll(player);
            api.handle(new Request("LOGOUT", null, player, "POST", "/api/logout", null,
                    clientIp(ex), now), (s, j) -> { });
        }
        cookie(ex, "MCAGORA_SESSION=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0");
        respond.accept(200, "{\"ok\":true}");
    }

    private void handleApi(HttpExchange ex, String method, String path, String ip, long now,
                           BiConsumer<Integer, String> respond) throws IOException {
        WebSupport.Session session = currentSession(ex, now);
        if (session == null) {
            respond.accept(401, "{\"ok\":false,\"error\":\"unauthorized\"}");
            return;
        }
        if ("POST".equals(method) || "PUT".equals(method) || "DELETE".equals(method)) {
            String csrf = ex.getRequestHeaders().getFirst("X-CSRF-Token");
            if (csrf == null || !csrf.equals(session.csrf)) {
                respond.accept(403, "{\"ok\":false,\"error\":\"csrf\"}");
                return;
            }
        }
        String body = "POST".equals(method) || "PUT".equals(method) ? readBody(ex, respond) : null;
        if (body == null && ("POST".equals(method) || "PUT".equals(method))) return;
        api.handle(new Request("API", null, session.player, method, path, body, ip, now),
                respond);
    }

    // ---------- 工具 ----------

    private UUID sessionPlayer(HttpExchange ex, long now) {
        WebSupport.Session s = currentSession(ex, now);
        return s == null ? null : s.player;
    }

    private WebSupport.Session currentSession(HttpExchange ex, long now) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) return null;
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String p = part.trim();
                if (p.startsWith("MCAGORA_SESSION=")) {
                    return sessions.get(p.substring("MCAGORA_SESSION=".length()), now);
                }
            }
        }
        return null;
    }

    private String readBody(HttpExchange ex, BiConsumer<Integer, String> respond) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(maxBodyBytes + 1);
        if (raw.length > maxBodyBytes) {
            respond.accept(413, "{\"ok\":false,\"error\":\"body-too-large\"}");
            return null;
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    private void cookie(HttpExchange ex, String value) {
        ex.getResponseHeaders().add("Set-Cookie", value);
    }

    private void serveStatic(HttpExchange ex, String path, AtomicBoolean done) throws IOException {
        if (path.equals("/") || path.isEmpty()) path = "/index.html";
        String resource = "web" + (path.startsWith("/") ? path : "/" + path);
        var in = getClass().getResourceAsStream("/" + resource);
        if (in == null) {
            if (done.compareAndSet(false, true)) {
                respond(ex, 404, "{\"ok\":false,\"error\":\"not-found\"}");
            }
            return;
        }
        String type = path.endsWith(".html") ? "text/html; charset=utf-8"
                : path.endsWith(".js") ? "application/javascript; charset=utf-8"
                : path.endsWith(".css") ? "text/css; charset=utf-8" : "application/octet-stream";
        byte[] body = in.readAllBytes();
        ex.getResponseHeaders().add("Content-Type", type);
        addSecurityHeaders(ex);
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
        done.set(true);
    }

    private void respond(HttpExchange ex, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        addSecurityHeaders(ex);
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
        ex.close();
    }

    private void addSecurityHeaders(HttpExchange ex) {
        ex.getResponseHeaders().add("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().add("X-Frame-Options", "DENY");
        ex.getResponseHeaders().add("Referrer-Policy", "no-referrer");
        ex.getResponseHeaders().add("Cache-Control", "no-store");
        // 脚本/样式全部走同源外部文件（web/app.js、web/app.css），因此无需 'unsafe-inline'：
        // 之前 index.html 用内联 <script>/onclick，被 default-src 'self' 拦掉，导致“点登录没反应”。
        ex.getResponseHeaders().add("Content-Security-Policy",
                "default-src 'self'; img-src 'self' data: https://mc-heads.net https://crafatar.com; style-src 'self'; "
                        + "script-src 'self'; base-uri 'none'; form-action 'self'");
    }

    private String clientIp(HttpExchange ex) {
        String xff = ex.getRequestHeaders().getFirst("X-Forwarded-For");
        if (xff != null && !xff.isEmpty() && trustProxyMode) {
            return xff.split(",")[0].trim();
        }
        return ex.getRemoteAddress().getAddress().getHostAddress();
    }
}
