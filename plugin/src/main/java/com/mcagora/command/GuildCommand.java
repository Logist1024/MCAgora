package com.mcagora.command;

import com.mcagora.economy.Money;
import com.mcagora.guild.Guild;
import com.mcagora.guild.GuildService;
import com.mcagora.guild.TreasuryService;
import com.mcagora.gui.GuildPanel;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * /guild 全套命令（§3 玩法规则 + §3.4 权限）。
 */
public final class GuildCommand implements CommandExecutor {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JavaPlugin plugin;
    private final GuildService guilds;
    private final TreasuryService treasury;
    private final GuildPanel panel;

    public GuildCommand(JavaPlugin plugin, GuildService guilds, TreasuryService treasury, GuildPanel panel) {
        this.plugin = plugin;
        this.guilds = guilds;
        this.treasury = treasury;
        this.panel = panel;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("[MCAgora] /guild 仅玩家可用；管理员请用 /gadmin");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        switch (sub) {
            case "", "panel" -> panel.open(player);
            case "info" -> info(player);
            case "invite" -> {
                if (args.length != 2) {
                    player.sendMessage("§6用法：§f/guild invite <玩家>（会长/干部）");
                    return true;
                }
                Player target = plugin.getServer().getPlayerExact(args[1]);
                if (target == null) {
                    player.sendMessage("§c玩家「" + args[1] + "」不在线");
                    return true;
                }
                try {
                    guilds.invite(player.getUniqueId(), player.getName(),
                            target.getUniqueId(), target.getName());
                    player.sendMessage("§a已邀请 " + target.getName() + " 加入公会（邀请 "
                            + (plugin.getConfig().getInt("guild.invite-expire-seconds", 300) / 60)
                            + " 分钟内有效）");
                    target.sendMessage("§e[MCAgora] §f" + player.getName() + " 邀请你加入公会，"
                            + " 用 §6/guild accept§f 同意（§7/guild accept <公会名> 可指定§f）");
                } catch (GuildService.GuildRuleException e) {
                    player.sendMessage("§c" + e.getMessage());
                }
            }
            case "accept" -> {
                String guildName = args.length >= 2 ? args[1] : null;
                try {
                    Guild g = guilds.accept(player.getUniqueId(), player.getName(), guildName);
                    player.sendMessage("§a你已加入公会「" + g.name() + "」[" + g.tag() + "]");
                } catch (GuildService.GuildRuleException e) {
                    player.sendMessage("§c" + e.getMessage());
                }
            }
            case "invites" -> {
                List<String> invites = guilds.myInvites(player.getUniqueId());
                if (invites.isEmpty()) {
                    player.sendMessage("§f你当前没有有效邀请");
                } else {
                    player.sendMessage("§6有效邀请：§f" + String.join("、", invites));
                }
            }
            case "leave", "quit" -> {
                try {
                    guilds.leave(player.getUniqueId(), player.getName());
                    player.sendMessage("§a你已退出公会");
                } catch (GuildService.GuildRuleException e) {
                    player.sendMessage("§c" + e.getMessage());
                }
            }
            case "kick" -> {
                if (args.length != 2) {
                    player.sendMessage("§6用法：§f/guild kick <成员>（会长可踢干部与成员；干部只能踢成员）");
                    return true;
                }
                UUID target = resolveMember(player, args[1]);
                if (target == null) {
                    return true;
                }
                try {
                    guilds.kick(player.getUniqueId(), player.getName(), target, args[1]);
                    player.sendMessage("§a已将 " + args[1] + " 移出公会（其 24 小时内不可再被邀请）");
                } catch (GuildService.GuildRuleException e) {
                    player.sendMessage("§c" + e.getMessage());
                }
            }
            case "promote" -> role(player, args, true);
            case "demote" -> role(player, args, false);
            case "leader" -> leader(player, args);
            case "disband" -> disband(player, args);
            case "deposit", "donate" -> deposit(player, args);
            case "setrate" -> setrate(player, args);
            default -> help(player);
        }
        return true;
    }

    private void info(Player player) {
        GuildService.Membership ms;
        try {
            ms = guilds.requireMembership(player.getUniqueId());
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
            return;
        }
        Guild g = ms.guild();
        List<Guild.Member> members = guilds.membersOf(g.id());
        String created = ZonedDateTime.ofInstant(Instant.ofEpochMilli(g.createdAt()),
                java.time.ZoneId.systemDefault()).format(DATE);
        player.sendMessage("§6===== 公会 " + g.name() + " [" + g.tag() + "] =====");
        player.sendMessage("§f会长：§e" + g.leaderName() + "§f｜成员：§e" + members.size() + "/"
                + plugin.getConfig().getInt("guild.max-members", 30));
        player.sendMessage("§f资金池：§e" + Money.format(g.treasuryCents()) + " 金币§f（存入即属公会、不可提取）");
        player.sendMessage("§f抽成费率：§e干部 " + Money.describeRate(g.officerRateMilli())
                + "§f｜成员 " + Money.describeRate(g.memberRateMilli()) + "§f（会长免收）");
        player.sendMessage("§f创建时间：§e" + created + "§f｜你的职位：§e" + ms.role().display());
    }

    private void role(Player player, String[] args, boolean up) {
        if (args.length != 2) {
            player.sendMessage("§6用法：§f/guild " + (up ? "promote" : "demote") + " <成员>（会长专用）");
            return;
        }
        UUID target = resolveMember(player, args[1]);
        if (target == null) {
            return;
        }
        try {
            if (up) {
                guilds.promote(player.getUniqueId(), player.getName(), target, args[1]);
                player.sendMessage("§a已升职 " + args[1] + " 为干部");
            } else {
                guilds.demote(player.getUniqueId(), player.getName(), target, args[1]);
                player.sendMessage("§a已降职 " + args[1] + " 为普通成员");
            }
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
        }
    }

    private void leader(Player player, String[] args) {
        if (args.length == 2 && "confirm".equalsIgnoreCase(args[1])) {
            try {
                guilds.confirmTransfer(player.getUniqueId(), player.getName());
                player.sendMessage("§a转让完成：你已成为干部，新会长已就任");
            } catch (GuildService.GuildRuleException e) {
                player.sendMessage("§c" + e.getMessage());
            }
            return;
        }
        if (args.length != 2) {
            player.sendMessage("§6用法：§f/guild leader <成员>，然后 §6/guild leader confirm 确认（30 秒内）");
            return;
        }
        UUID target = resolveMember(player, args[1]);
        if (target == null) {
            return;
        }
        try {
            guilds.requestTransfer(player.getUniqueId(), player.getName(), target, args[1]);
            player.sendMessage("§e确认将会长转让给「" + args[1]
                    + "」？§f转让后你将成为干部。§e30 秒内输入 §6/guild leader confirm §e确认");
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
        }
    }

    private void disband(Player player, String[] args) {
        if (args.length == 2 && "confirm".equalsIgnoreCase(args[1])) {
            try {
                guilds.confirmDisband(player.getUniqueId(), player.getName());
                player.sendMessage("§a公会已解散，资金池余额已退还会长");
            } catch (GuildService.GuildRuleException e) {
                player.sendMessage("§c" + e.getMessage());
            }
            return;
        }
        try {
            guilds.requestDisband(player.getUniqueId());
            player.sendMessage("§e解散公会将：移除全部成员、领地（后续 Phase）、并退还会长资金池余额。");
            player.sendMessage("§e此操作不可撤销！§f30 秒内输入 §6/guild disband confirm §e确认");
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
        }
    }

    private void deposit(Player player, String[] args) {
        if (args.length != 2) {
            player.sendMessage("§6用法：§f/guild deposit <金额|all>（全员可存入，存入即属公会、不可提取）");
            return;
        }
        long cents;
        if ("all".equalsIgnoreCase(args[1])) {
            cents = 0;
        } else {
            cents = Money.parseGold(args[1]);
            if (cents < 0) {
                player.sendMessage("§c金额格式错误（示例：100 或 99.50 或 all）");
                return;
            }
        }
        var result = treasury.deposit(player.getUniqueId(), player.getName(), cents);
        player.sendMessage(result.success() ? "§a" + result.message() : "§c" + result.message());
    }

    private void setrate(Player player, String[] args) {
        if (args.length != 3) {
            player.sendMessage("§6用法：§f/guild setrate <officer|member> <费率>（会长专用，如 0.005）");
            return;
        }
        boolean officer = switch (args[1].toLowerCase()) {
            case "officer", "干部" -> true;
            case "member", "成员" -> false;
            default -> {
                player.sendMessage("§c身份须为 officer 或 member");
                yield false;
            }
        };
        double rate;
        try {
            rate = Double.parseDouble(args[2]);
        } catch (NumberFormatException e) {
            player.sendMessage("§c费率格式错误（如 0.005 = 0.5%）");
            return;
        }
        int rateMilli = (int) Math.round(rate * 1000.0);
        try {
            guilds.setRate(player.getUniqueId(), player.getName(), officer, rateMilli);
            player.sendMessage("§a已设置" + (officer ? "干部" : "成员") + "抽成费率为 "
                    + Money.describeRate(rateMilli));
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
        }
    }

    /** 在自己公会成员中解析玩家名（在线/成员表）。 */
    private UUID resolveMember(Player player, String name) {
        GuildService.Membership ms;
        try {
            ms = guilds.requireMembership(player.getUniqueId());
        } catch (GuildService.GuildRuleException e) {
            player.sendMessage("§c" + e.getMessage());
            return null;
        }
        for (Guild.Member m : guilds.membersOf(ms.guild().id())) {
            if (m.name() != null && m.name().equalsIgnoreCase(name)) {
                return m.uuid();
            }
        }
        player.sendMessage("§c「" + name + "」不是你的公会成员");
        return null;
    }

    private void help(Player player) {
        player.sendMessage("§6===== 公会命令 =====");
        player.sendMessage("§f/guild §7(或 /guild panel) 打开公会面板");
        player.sendMessage("§f/guild info §7查看公会信息");
        player.sendMessage("§f/guild invite <玩家> §7邀请（会长/干部）");
        player.sendMessage("§f/guild accept [公会名] §7接受邀请 ｜ /guild invites 查看邀请");
        player.sendMessage("§f/guild leave §7退会（会长需先转让/解散）");
        player.sendMessage("§f/guild kick <成员> §7踢人（冷却 24h 全服）");
        player.sendMessage("§f/guild promote|demote <成员> §7升降职（会长）");
        player.sendMessage("§f/guild leader <成员> §7转让会长（需 confirm）");
        player.sendMessage("§f/guild disband §7解散公会（需 confirm）");
        player.sendMessage("§f/guild deposit <金额|all> §7向资金池存入/捐献（全员）");
        player.sendMessage("§f/guild setrate <officer|member> <费率> §7设置抽成（会长，0~0.05）");
        player.sendMessage("§f/gchat <消息> §7公会聊天");
    }
}
