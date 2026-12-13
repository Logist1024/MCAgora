package com.mcagora.listener;

import com.mcagora.core.MCAgoraPlugin;
import com.mcagora.economy.BalanceService;
import com.mcagora.guild.GuildService;
import com.mcagora.guild.TreasuryService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 玩家进服监听：
 *
 * <ul>
 *   <li>账户幂等初始化（异步写队列）；</li>
 *   <li>资金池低于预警线且身份为会长/干部时登录提醒（§3.7）；</li>
 *   <li>成员 last_seen 刷新（供会长离线移交后续 Phase 使用，§3.5）。</li>
 * </ul>
 */
public final class PlayerListener implements Listener {

    private final MCAgoraPlugin plugin;
    private final BalanceService balance;
    private final TreasuryService treasury;
    private final GuildService guildService;

    public PlayerListener(MCAgoraPlugin plugin, BalanceService balance,
                          TreasuryService treasury, GuildService guildService) {
        this.plugin = plugin;
        this.balance = balance;
        this.treasury = treasury;
        this.guildService = guildService;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        balance.ensureAccount(player.getUniqueId(), player.getName());
        // 登录预警提醒（同步读，毫秒级）
        treasury.onLoginReminder(player.getUniqueId());
        // last_seen 刷新（异步写队列）
        plugin.database().submit("touch-last-seen", conn -> {
            try (var ps = conn.prepareStatement(
                    "UPDATE guild_members SET last_seen=? WHERE uuid=?")) {
                ps.setLong(1, System.currentTimeMillis());
                ps.setString(2, player.getUniqueId().toString());
                ps.executeUpdate();
            }
            return null;
        });
    }
}
