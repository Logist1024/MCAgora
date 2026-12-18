package dev.mcagora;

import dev.mcagora.support.TestEnv;
import dev.mcagora.web.TokenService;
import dev.mcagora.web.WebSupport;
import dev.mcagora.web.WebServer;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §11.4 网页鉴权门禁：token 只存哈希、过期、重置后旧 token 失效；
 * 限流窗口；会话过期；确认令牌一次性；监听地址安全规则。
 */
class WebAuthTest {

    private static final long NOW = TestEnv.millis("2026-12-20T12:00");

    private long countTokens(TestEnv env) throws Exception {
        return env.queue.joinNow(conn -> {
            try (var st = conn.createStatement();
                 var rs = st.executeQuery("SELECT COUNT(*) FROM web_tokens")) {
                return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
            }
        }).value;
    }

    private String storedHash(TestEnv env) throws Exception {
        return env.queue.joinNow(conn -> {
            try (var st = conn.createStatement();
                 var rs = st.executeQuery("SELECT token_hash FROM web_tokens")) {
                return dev.mcagora.util.Result.success(rs.next() ? rs.getString(1) : null);
            }
        }).value;
    }

    // ---------- token：只存哈希、过期、重置失效 ----------

    @Test
    void tokenStoresHashOnlyAndVerifies() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            env.seed(TestEnv.uuid(1), "alice", 0);
            TokenService tokens = new TokenService(env.queue, () -> 7L);
            String plain = tokens.create(TestEnv.uuid(1), "alice", NOW)
                    .get(5, TimeUnit.SECONDS);
            assertNotNull(plain);
            assertNotEquals(plain, TokenService.sha256Hex(plain));
            // 库里只有哈希，没有明文
            String stored = storedHash(env);
            assertNotNull(stored);
            assertEquals(TokenService.sha256Hex(plain), stored);
            assertFalse(stored.contains(plain));
            assertEquals(1, countTokens(env));
            // 明文可登录
            assertEquals(TestEnv.uuid(1),
                    tokens.verify(plain, NOW).get(5, TimeUnit.SECONDS));
            // 其他明文不可
            assertNull(tokens.verify(plain + "x", NOW).get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void tokenExpiryAndResetInvalidation() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            env.seed(TestEnv.uuid(1), "alice", 0);
            TokenService tokens = new TokenService(env.queue, () -> 7L);
            String plain = tokens.create(TestEnv.uuid(1), "alice", NOW).get(5, TimeUnit.SECONDS);
            // 过期（第 8 天）
            long day8 = NOW + 8L * 86_400_000;
            assertNull(tokens.verify(plain, day8).get(5, TimeUnit.SECONDS));
            assertEquals(TestEnv.uuid(1),
                    tokens.verify(plain, NOW + 6L * 3600_000).get(5, TimeUnit.SECONDS));
            // 重置：旧 token 立即失效
            assertTrue(tokens.revoke(TestEnv.uuid(1), "alice", NOW).get(5, TimeUnit.SECONDS));
            assertNull(tokens.verify(plain, NOW).get(5, TimeUnit.SECONDS));
            // 新 token 可用
            String plain2 = tokens.create(TestEnv.uuid(1), "alice", NOW).get(5, TimeUnit.SECONDS);
            assertEquals(TestEnv.uuid(1), tokens.verify(plain2, NOW).get(5, TimeUnit.SECONDS));
            // 一人一枚：仍只有一行
            assertEquals(1, countTokens(env));
        }
    }

    // ---------- 登录限流窗口（§11.4：10 分钟 5 次 → 锁 15 分钟） ----------

    @Test
    void loginRateLimitWindowAndLock() {
        WebSupport.LoginRateLimiter limiter = new WebSupport.LoginRateLimiter(
                5, 10 * 60_000L, 15 * 60_000L);
        long t0 = 1_000_000L;
        assertFalse(limiter.isLocked("1.2.3.4", t0));
        for (int i = 0; i < 4; i++) {
            limiter.recordFailure("1.2.3.4", t0 + i * 60_000L);
        }
        assertFalse(limiter.isLocked("1.2.3.4", t0 + 4 * 60_000L), "4 次失败不锁定");
        limiter.recordFailure("1.2.3.4", t0 + 5 * 60_000L); // 第 5 次（仍在 10 分钟窗口内）
        assertTrue(limiter.isLocked("1.2.3.4", t0 + 5 * 60_000L));
        assertTrue(limiter.isLocked("1.2.3.4", t0 + 19 * 60_000L), "15 分钟锁定期内");
        assertFalse(limiter.isLocked("1.2.3.4", t0 + 20 * 60_000L + 1), "锁定解除");
        // 窗口外失败重新计数
        limiter.recordFailure("5.6.7.8", t0);
        limiter.recordFailure("5.6.7.8", t0 + 11 * 60_000L); // 窗口外 → 重新从 1 计
        assertEquals(1, limiter.failures("5.6.7.8"));
        // 成功登录清零
        limiter.recordFailure("9.9.9.9", t0);
        limiter.recordFailure("9.9.9.9", t0);
        limiter.clear("9.9.9.9");
        assertEquals(0, limiter.failures("9.9.9.9"));
        // 不同 IP 互不影响
        limiter.recordFailure("1.2.3.4", t0 + 21 * 60_000L);
        assertFalse(limiter.isLocked("8.8.8.8", t0 + 21 * 60_000L));
    }

    // ---------- 会话过期 ----------

    @Test
    void sessionExpiry() {
        WebSupport.SessionManager sm = new WebSupport.SessionManager(60_000L);
        long t0 = 1_000_000L;
        var s = sm.create(TestEnv.uuid(2), t0);
        assertNotNull(sm.get(s.id, t0 + 30_000));
        assertEquals(TestEnv.uuid(2), sm.get(s.id, t0 + 59_000).player);
        assertNull(sm.get(s.id, t0 + 60_001), "过期会话无效");
        // revokeAll
        var s2 = sm.create(TestEnv.uuid(2), t0);
        var s3 = sm.create(TestEnv.uuid(3), t0);
        sm.revokeAll(TestEnv.uuid(2));
        assertNull(sm.get(s2.id, t0));
        assertNotNull(sm.get(s3.id, t0));
    }

    // ---------- 确认令牌一次性（§7.4 两步确认） ----------

    @Test
    void confirmTokenOneTimeAndBound() {
        WebSupport.ConfirmTokens ct = new WebSupport.ConfirmTokens(60_000L);
        long t0 = 1_000_000L;
        var player = TestEnv.uuid(1);
        String token = ct.issue(player, "guild:deposit", "hash1", t0);
        // 错误参数哈希 → 拒绝（令牌已被消费？设计：consume 先取走，绑定不符也算消费）
        assertFalse(ct.consume(player, "guild:deposit", "WRONG", token, t0));
        assertFalse(ct.consume(player, "guild:deposit", "hash1", token, t0 + 1),
                "一次性：上一步取走后不可复用");
        // 重新签发 → 正确消费
        String token2 = ct.issue(player, "guild:deposit", "hash1", t0);
        assertTrue(ct.consume(player, "guild:deposit", "hash1", token2, t0));
        assertFalse(ct.consume(player, "guild:deposit", "hash1", token2, t0), "用过即失效");
        // 过期
        String token3 = ct.issue(player, "land:rent", "h", t0);
        assertFalse(ct.consume(player, "land:rent", "h", token3, t0 + 61_000), "60 秒后过期");
        // 他人令牌不可用
        String token4 = ct.issue(player, "guild:dissolve", "h2", t0);
        assertFalse(ct.consume(TestEnv.uuid(9), "guild:dissolve", "h2", token4, t0));
    }

    // ---------- 监听地址安全规则（§11.4/D-023） ----------

    @Test
    void bindAddressSecurityRules() {
        // 本机地址任意放行
        assertOk("127.0.0.1", false, false, false);
        assertOk("localhost", false, false, false);
        // 非本机 + TLS → 放行
        assertOk("0.0.0.0", true, false, false);
        assertOk("192.168.1.5", true, false, false);
        // 非本机 + 可信反代声明 → 放行
        assertOk("0.0.0.0", false, true, false);
        // 非本机 + 显式明文允许 → 放行
        assertOk("0.0.0.0", false, false, true);
        // 非本机 + 全无 → 拒绝
        assertReject("0.0.0.0", false, false, false);
        assertReject("192.168.1.5", false, false, false);
    }

    private void assertOk(String bind, boolean tls, boolean proxy, boolean plain) {
        WebServer.validateBind(bind, tls, proxy, plain); // 不抛即通过
    }

    private void assertReject(String bind, boolean tls, boolean proxy, boolean plain) {
        try {
            WebServer.validateBind(bind, tls, proxy, plain);
            throw new AssertionError("应拒绝启动：" + bind);
        } catch (IllegalArgumentException expected) {
            // 预期
        }
    }
}
