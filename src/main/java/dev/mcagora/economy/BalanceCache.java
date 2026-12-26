package dev.mcagora.economy;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.util.Result;

import java.util.UUID;

/**
 * 余额缓存回填（0.6.1 / 决策 D-049）：商店购买等扣款事务成功后，异步读取权威余额并刷新
 * {@code DataCache}，消除 {@code /balance} 与网页总览的短时旧余额。仅影响展示缓存，不改数据库。
 * 读事务排在写事务之后（同一串行队列），可读到已提交的新余额。
 */
public final class BalanceCache {

    private BalanceCache() {}

    public static void refresh(McAgoraPlugin plugin, UUID uuid) {
        plugin.queue().submit(conn -> Result.success(Ledger.balanceOf(conn, uuid)))
                .thenAccept(r -> {
                    if (r == null || !r.ok || r.value == null) return;
                    AccountView acc = plugin.cache().account(uuid);
                    if (acc != null) {
                        plugin.cache().putAccount(new AccountView(
                                uuid, acc.name(), (Long) r.value, acc.lastSeen()));
                    }
                });
    }
}
