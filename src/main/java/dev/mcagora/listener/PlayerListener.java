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
                    // 邮箱未领取提示（§4.6）
                    plugin.delivery().mailCountAsync(p.getUniqueId()).whenComplete((n, t2) ->
                            plugin.scheduler().sync(() -> {
                                if (t2 == null && n != null && n > 0 && p.isOnline()) {
                                    plugin.messages().sendSuggest(p, "mail.join-notice", "/mail", n);
                                }
                            }));
                    // 领地租务离线补提醒（决策 D-010：每人每日 1 次）
                    landLoginReminders(p, now);
                }));
        // 快照刷新（邀请缓存）
        plugin.guilds().refreshInvites(p.getUniqueId(), now);
    }

    /** 领地登录补提醒：按租约现状汇总宽限/将到期/释放中（离线错过的日结通知由此补齐）。 */
    private void landLoginReminders(Player p, long now) {
        var guild = plugin.cache().guildOf(p.getUniqueId());
        if (guild == null) return;
        var leases = plugin.land().leasesOfGuild(guild.id());
        if (leases.isEmpty()) return;
        var soon = dev.mcagora.util.DayKey.plusDays(dev.mcagora.util.DayKey.of(now,
                plugin.config().timezone()), 2);
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (var v : leases) {
            boolean grace = "GRACE".equals(v.state());
            boolean releasing = "RELEASING".equals(v.state());
            boolean expiring = v.paidUntilDay() != null
                    && v.paidUntilDay().compareTo(soon) <= 0;
            if (grace || releasing || expiring) {
                String stateText = releasing
                        ? plugin.messages().raw("land.state-RELEASING")
                        : grace ? plugin.messages().raw("land.state-GRACE",
                                v.graceUntilDay() == null ? "?" : v.graceUntilDay())
                        : plugin.messages().raw("land.state-ACTIVE");
                lines.add(plugin.messages().raw("land.login-summary-line", v.cx(), v.cz(), stateText));
            }
        }
        if (lines.isEmpty()) return;
        // 每人每日 1 次（guild_notify 按日去重，事务内判定）
        plugin.land().markLoginNotice(guild.id(), p.getUniqueId(), now)
                .whenComplete((first, t) -> plugin.scheduler().sync(() -> {
                    if (t == null && Boolean.TRUE.equals(first)) {
                        p.sendMessage(plugin.messages().prefix()
                                + plugin.messages().raw("land.login-summary-header"));
                        for (String line : lines) p.sendMessage(line);
                    }
                }));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        plugin.ledger().touch(e.getPlayer().getUniqueId(), e.getPlayer().getName(),
                System.currentTimeMillis());
        plugin.prompts().cancel(e.getPlayer().getUniqueId());
        // 任务进度立即落库（§4.5）
        plugin.taskProgress().flushAndDrop(e.getPlayer().getUniqueId());
    }

    /** GUI 提示输入捕获：有活动 Prompt 时吞掉该条聊天并回主线程分发。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        var prompt = plugin.prompts().take(p.getUniqueId(), System.currentTimeMillis());
        if (prompt == null) return;
        e.setCancelled(true);
        String message = e.getMessage();
        plugin.scheduler().sync(() -> {
            if (!p.isOnline()) return;
            String trimmed = message.trim();
            if (trimmed.equals("取消")) return;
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
                case MARKET_LIST -> plugin.marketCommand().doListHand(p, trimmed,
                        p.getInventory().getItemInMainHand().getAmount(), prompt.itemVersion());
            }
        });
    }
}
