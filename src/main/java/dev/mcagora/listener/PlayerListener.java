package dev.mcagora.listener;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** 进出服与聊天输入（GUI 提示流程）监听。 */
public final class PlayerListener implements Listener {

    private final McAgoraPlugin plugin;

    public PlayerListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        long now = System.currentTimeMillis();
        plugin.ledger().touch(p.getUniqueId(), p.getName(), now).whenComplete((r, t) ->
                plugin.scheduler().sync(() -> {
                    // 待处理邀请提示
                    var invites = plugin.cache().invitesOf(p.getUniqueId());
                    for (var v : invites) {
                        var inviter = plugin.cache().account(v.inviter());
                        plugin.messages().send(p, "guild.invite-received",
                                inviter == null ? "?" : inviter.name(), v.guildName(),
                                Math.max(1, (v.expiresAt() - now) / 60000L));
                    }
                    // 资金池预警登录提醒（会长/干部，每日至多 1 次）
                    plugin.fundWarn().onJoin(p);
                }));
        // 快照刷新（邀请缓存）
        plugin.guilds().refreshInvites(p.getUniqueId(), now);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        plugin.ledger().touch(e.getPlayer().getUniqueId(), e.getPlayer().getName(),
                System.currentTimeMillis());
        plugin.prompts().cancel(e.getPlayer().getUniqueId());
    }

    /** GUI 提示输入捕获：有活动 Prompt 时吞掉该条聊天并回主线程分发。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        if (plugin.prompts().peek(p.getUniqueId()) == null) return;
        e.setCancelled(true);
        String message = e.getMessage();
        plugin.scheduler().sync(() -> {
            var prompt = plugin.prompts().take(p.getUniqueId(), System.currentTimeMillis());
            if (prompt == null || !p.isOnline()) return;
            String trimmed = message.trim();
            switch (prompt.type()) {
                case INVITE -> plugin.guildCommand().doInvite(p, trimmed);
                case DEPOSIT -> plugin.guildCommand().doDeposit(p, trimmed);
                case FEE -> {
                    String[] parts = trimmed.split("\\s+");
                    if (parts.length < 2) {
                        plugin.messages().send(p, "guild.fee-usage");
                        return;
                    }
                    plugin.guildCommand().doFee(p, parts[0], parts[1]);
                }
            }
        });
    }
}
