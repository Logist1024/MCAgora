package dev.mcagora.web;

import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 网页 token 服务（§7.2/§11.4）：明文只在生成时展示一次；库中只存 SHA-256 哈希；
 * 有效期默认 7 天（可配置）；可随时重置失效（/web reset 旧 token 立即失效）。
 */
public final class TokenService {

    private final WriteQueue queue;
    private final java.util.function.Supplier<Long> tokenDays;
    private final SecureRandom random = new SecureRandom();

    public TokenService(WriteQueue queue, java.util.function.Supplier<Long> tokenDays) {
        this.queue = queue;
        this.tokenDays = tokenDays;
    }

    /** 生成新 token（旧的立即失效）：返回明文（仅此一次）。 */
    public CompletableFuture<String> create(UUID player, String actor, long now) {
        byte[] raw = new byte[24];
        random.nextBytes(raw);
        String plain = HexFormat.of().formatHex(raw);
        String hash = sha256Hex(plain);
        long expire = now + tokenDays.get() * 86_400_000L;
        return queue.submitTx(conn -> {
            // 旧 token 直接覆盖（一人一枚；重置 = create）
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO web_tokens(uuid, token_hash, created_at, expires_at, revoked) "
                            + "VALUES(?,?,?,?,0) ON CONFLICT(uuid) DO UPDATE SET "
                            + "token_hash=excluded.token_hash, created_at=excluded.created_at, "
                            + "expires_at=excluded.expires_at, revoked=0")) {
                ps.setString(1, Ids.fmt(player));
                ps.setString(2, hash);
                ps.setLong(3, now);
                ps.setLong(4, expire);
                ps.executeUpdate();
            }
            dev.mcagora.audit.AuditLog.write(conn, now, actor,
                    dev.mcagora.audit.AuditLog.WEB_TOKEN_CREATE,
                    null, Ids.fmt(player), "days=" + tokenDays.get());
            return Result.success(plain);
        }).thenApply(r -> r.ok ? r.value : null);
    }

    /** 重置失效（/web reset）。 */
    public CompletableFuture<Boolean> revoke(UUID player, String actor, long now) {
        return queue.submitTx(conn -> {
            int n;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE web_tokens SET revoked=1 WHERE uuid=?")) {
                ps.setString(1, Ids.fmt(player));
                n = ps.executeUpdate();
            }
            dev.mcagora.audit.AuditLog.write(conn, now, actor,
                    dev.mcagora.audit.AuditLog.WEB_TOKEN_RESET, null, Ids.fmt(player),
                    "revoked=" + n);
            return Result.success(n > 0);
        }).thenApply(r -> r.ok && Boolean.TRUE.equals(r.value));
    }

    /** 校验（登录）：哈希匹配、未撤销、未过期 → 返回玩家；否则 null。 */
    public CompletableFuture<UUID> verify(String plainToken, long now) {
        String hash = sha256Hex(plainToken == null ? "" : plainToken);
        return queue.submit(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT uuid FROM web_tokens WHERE token_hash=? AND revoked=0 AND expires_at>?")) {
                ps.setString(1, hash);
                ps.setLong(2, now);
                try (ResultSet rs = ps.executeQuery()) {
                    return Result.success(rs.next() ? Ids.parse(rs.getString(1)) : null);
                }
            }
        }).thenApply(r -> r.ok ? r.value : null);
    }

    public static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
