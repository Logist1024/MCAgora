package dev.mcagora.web;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 网页安全三件套（纯内存，无 Bukkit / 无 IO，可注入时钟测试）：
 * 1) LoginRateLimiter：同 IP 10 分钟内失败 5 次 → 锁定 15 分钟（§11.4，可配置）；
 * 2) SessionManager：token 换 HttpOnly 会话 Cookie，含 CSRF 令牌；
 * 3) ConfirmTokens：两步确认的一次性确认令牌（60 秒有效，绑定玩家+动作+参数哈希）。
 */
public final class WebSupport {

    private WebSupport() {}

    // ---------- 登录限流 ----------

    public static final class LoginRateLimiter {
        private record State(int failures, long windowStart, long lockedUntil) {}

        private final Map<String, State> byIp = new ConcurrentHashMap<>();
        private final int maxFailures;
        private final long windowMillis;
        private final long lockMillis;

        public LoginRateLimiter(int maxFailures, long windowMillis, long lockMillis) {
            this.maxFailures = maxFailures;
            this.windowMillis = windowMillis;
            this.lockMillis = lockMillis;
        }

        /** 是否被锁定（锁定中自动清理过期项）。 */
        public boolean isLocked(String ip, long now) {
            State s = byIp.get(ip);
            if (s == null) return false;
            if (s.lockedUntil() > now) return true;
            // 锁定过期且窗口过期 → 清掉
            if (s.lockedUntil() > 0 && s.lockedUntil() <= now
                    && now - s.windowStart() > windowMillis + lockMillis) {
                byIp.remove(ip);
            }
            return false;
        }

        /** 记录一次失败：窗口内第 max 次 → 进入锁定。 */
        public void recordFailure(String ip, long now) {
            byIp.compute(ip, (k, s) -> {
                if (s == null || now - s.windowStart() > windowMillis) {
                    return new State(1, now, 0);
                }
                int f = s.failures() + 1;
                if (f >= maxFailures) {
                    return new State(f, s.windowStart(), now + lockMillis);
                }
                return new State(f, s.windowStart(), 0);
            });
        }

        /** 登录成功清除该 IP 计数。 */
        public void clear(String ip) {
            byIp.remove(ip);
        }

        /** 测试辅助。 */
        public int failures(String ip) {
            State s = byIp.get(ip);
            return s == null ? 0 : s.failures();
        }
    }

    // ---------- 会话 ----------

    public static final class Session {
        public final String id;
        public final UUID player;
        public final String csrf;
        public final long createdAt;
        public final long expiresAt;

        Session(String id, UUID player, String csrf, long createdAt, long expiresAt) {
            this.id = id;
            this.player = player;
            this.csrf = csrf;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
        }
    }

    public static final class SessionManager {
        private static final SecureRandom RANDOM = new SecureRandom();
        private final Map<String, Session> sessions = new ConcurrentHashMap<>();
        private final long ttlMillis;

        public SessionManager(long ttlMillis) {
            this.ttlMillis = ttlMillis;
        }

        public Session create(UUID player, long now) {
            String id = randomToken();
            Session s = new Session(id, player, randomToken(), now, now + ttlMillis);
            sessions.put(id, s);
            return s;
        }

        /** 会话 id → 有效会话（过期即无效并清理）。 */
        public Session get(String sessionId, long now) {
            if (sessionId == null) return null;
            Session s = sessions.get(sessionId);
            if (s == null) return null;
            if (s.expiresAt <= now) {
                sessions.remove(sessionId);
                return null;
            }
            return s;
        }

        /** 登出 / 玩家重置 token 时踢掉全部会话。 */
        public void revokeAll(UUID player) {
            Iterator<Map.Entry<String, Session>> it = sessions.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getValue().player.equals(player)) it.remove();
            }
        }

        public int count() {
            return sessions.size();
        }

        static String randomToken() {
            byte[] raw = new byte[24];
            RANDOM.nextBytes(raw);
            return HexFormat.of().formatHex(raw);
        }
    }

    // ---------- 两步确认 ----------

    public static final class ConfirmTokens {
        private record Pending(UUID player, String action, String payloadHash, long expiresAt) {}

        private final Map<String, Pending> pending = new ConcurrentHashMap<>();
        private static final SecureRandom RANDOM = new SecureRandom();
        private final long ttlMillis;

        public ConfirmTokens(long ttlMillis) {
            this.ttlMillis = ttlMillis;
        }

        /** 预览：签发一次性确认令牌。 */
        public String issue(UUID player, String action, String payloadHash, long now) {
            String token = SessionManager.randomToken();
            pending.put(token, new Pending(player, action, payloadHash, now + ttlMillis));
            return token;
        }

        /** 提交：消费一次性令牌（绑定玩家+动作+参数哈希）；用过即失效。 */
        public boolean consume(UUID player, String action, String payloadHash,
                               String token, long now) {
            if (token == null) return false;
            Pending p = pending.remove(token); // 先取走：一次性
            if (p == null) return false;
            if (p.expiresAt() <= now) return false;
            return p.player().equals(player) && p.action().equals(action)
                    && p.payloadHash().equals(payloadHash);
        }
    }
}
