package com.mcagora.command;

import com.mcagora.guild.Guild;
import com.mcagora.guild.GuildService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * /gchat 公会专属聊天（§3.3：只有同公会成员能看到）。
 */
public final class GuildChatCommand implements CommandExecutor {

    private final GuildService guildService;

    public GuildChatCommand(GuildService guildService) {
        this.guildService = guildService;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("[MCAgora] 公会聊天仅玩家可用");
            return true;
        }
        if (args.length == 0) {
            player.sendMessage("§6用法：§f/gchat <消息>（或 /gc <消息>）");
            return true;
        }
        GuildService.Membership ms;
        try {
            ms = guildService.requireMembership(player.getUniqueId());
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
            return true;
        }
        String message = String.join(" ", args);
        String formatted = "§a[公会][" + ms.guild().tag() + "]§f<" + player.getName() + "> " + message;
        for (Guild.Member m : guildService.membersOf(ms.guild().id())) {
            Player online = player.getServer().getPlayer(m.uuid());
            if (online != null && online.isOnline()) {
                online.sendMessage(formatted);
            }
        }
        // 控制台同步可见（审计/运维）
        player.getServer().getLogger().info("[公会聊天] " + ms.guild().name() + " <"
                + player.getName() + "> " + message);
        return true;
    }
}
