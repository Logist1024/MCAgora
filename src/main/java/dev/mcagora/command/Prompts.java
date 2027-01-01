package dev.mcagora.command;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GUI 底栏按钮（邀请/存入/设置抽成）的聊天输入流程：
 * 关闭背包 → 玩家在聊天栏输入一行 → 捕获后按类型分发（30 秒超时）。
 */
public final class Prompts {

    public enum Type { INVITE, DEPOSIT, FEE, MARKET_LIST }

    public record Prompt(Type type, int guildId, String feeTarget, long expiresAtMillis, String itemVersion) {
        public Prompt(Type type, int guildId, String feeTarget, long expiresAtMillis) {
            this(type, guildId, feeTarget, expiresAtMillis, null);
        }
    }

    private final Map<UUID, Prompt> active = new ConcurrentHashMap<>();

    public void begin(UUID player, Prompt prompt) {
        active.put(player, prompt);
    }

    /** 取走（消费）一个未过期 Prompt；无或过期返回 null（过期则清理）。 */
    public Prompt take(UUID player, long now) {
        Prompt p = active.remove(player);
        if (p == null) return null;
        if (p.expiresAtMillis() < now) return null;
        return p;
    }

    public Prompt peek(UUID player) {
        return active.get(player);
    }

    public void cancel(UUID player) {
        active.remove(player);
    }
}
