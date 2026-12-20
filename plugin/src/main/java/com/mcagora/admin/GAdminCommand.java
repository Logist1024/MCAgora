package com.mcagora.admin;

import com.mcagora.audit.AuditLogger;
import com.mcagora.backup.BackupManager;
import com.mcagora.core.ConfigManager;
import com.mcagora.economy.BalanceService;
import com.mcagora.economy.Money;
import com.mcagora.guild.Guild;
import com.mcagora.guild.GuildService;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;

/**
 * /gadmin 管理员命令（§3.10 全部命令 + 权限 guilds.admin）。
 * 所有操作写审计日志（§11.7，与业务同事务）。
 */
public final class GAdminCommand implements CommandExecutor {

    private final JavaPlugin plugin;
    private final ConfigManager config;
    private final GuildService guilds;
    private final BackupManager backup;
    private final com.mcagora.storage.Database database;
    private final BalanceService balance;

    public GAdminCommand(JavaPlugin plugin, ConfigManager config, GuildService guilds,
                         BackupManager backup, com.mcagora.storage.Database database, BalanceService balance) {
        this.plugin = plugin;
        this.config = config;
        this.guilds = guilds;
        this.backup = backup;
        this.database = database;
        this.balance = balance;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("guilds.admin")) {
            sender.sendMessage("§c你没有管理员权限（guilds.admin）");
            return true;
        }
        if (args.length == 0) {
            help(sender);
            return true;
        }
        try {
            switch (args[0].toLowerCase()) {
                case "create" -> create(sender, args);
                case "dissolve" -> dissolve(sender, args);
                case "transfer" -> transfer(sender, args);
                case "info" -> info(sender, args);
                case "list" -> list(sender);
                case "reload" -> reload(sender);
                case "backup" -> doBackup(sender);
                case "grant" -> grant(sender, args);
                default -> help(sender);
            }
        } catch (GuildService.GuildRuleException e) {
            sender.sendMessage("§c" + e.getMessage());
        }
        return true;
    }

    private void create(CommandSender sender, String[] args) {
        if (args.length != 4) {
            sender.sendMessage("§6用法：§f/gadmin create <公会名> <标签> <会长玩家>");
            return;
        }
        String name = args[1];
        String tag = args[2];
        OfflinePlayer leader = plugin.getServer().getOfflinePlayer(args[3]);
        if (!leader.hasPlayedBefore() && !leader.isOnline()) {
            sender.sendMessage("§c会长玩家「" + args[3] + "」从未进过服，无法指定");
            return;
        }
        Guild g = guilds.adminCreate(sender.getName(), name, tag, leader.getUniqueId(),
                leader.getName() != null ? leader.getName() : args[3]);
        sender.sendMessage("§a公会「" + g.name() + "」[" + g.tag() + "] 已创建，会长："
                + g.leaderName() + "（默认抽成：干部 " + Money.describeRate(g.officerRateMilli())
                + " / 成员 " + Money.describeRate(g.memberRateMilli()) + "）");
    }

    private void dissolve(CommandSender sender, String[] args) {
        if (args.length != 2) {
            sender.sendMessage("§6用法：§f/gadmin dissolve <公会名>（资金池退还会长）");
            return;
        }
        guilds.adminDissolve(sender.getName(), args[1]);
        sender.sendMessage("§a公会「" + args[1] + "」已强制解散，资金池余额已退还现任会长（见审计日志）");
    }

    private void transfer(CommandSender sender, String[] args) {
        if (args.length != 3) {
            sender.sendMessage("§6用法：§f/gadmin transfer <公会名> <玩家>");
            return;
        }
        OfflinePlayer target = plugin.getServer().getOfflinePlayer(args[2]);
        if (!target.hasPlayedBefore() && !target.isOnline()) {
            sender.sendMessage("§c玩家「" + args[2] + "」从未进过服");
            return;
        }
        guilds.adminTransfer(sender.getName(), args[1], target.getUniqueId(),
                target.getName() != null ? target.getName() : args[2]);
        sender.sendMessage("§a公会「" + args[1] + "」会长已强制转让给 " + args[2]);
    }

    private void info(CommandSender sender, String[] args) {
        if (args.length != 2) {
            sender.sendMessage("§6用法：§f/gadmin info <公会名>");
            return;
        }
        Guild g = guilds.requireGuild(args[1]);
        List<Guild.Member> members = guilds.membersOf(g.id());
        sender.sendMessage("§6===== " + g.name() + " [" + g.tag() + "] (id=" + g.id() + ") =====");
        sender.sendMessage("§f会长：§e" + g.leaderName() + "§f｜成员：§e" + members.size() + "/" + config.maxMembers());
        sender.sendMessage("§f资金池：§e" + Money.format(g.treasuryCents()) + " 金币§f｜抽成：干部 "
                + Money.describeRate(g.officerRateMilli()) + " / 成员 " + Money.describeRate(g.memberRateMilli()));
        StringBuilder sb = new StringBuilder();
        for (Guild.Member m : members) {
            if (sb.length() > 0) {
                sb.append("§7, §f");
            }
            sb.append(m.name()).append("§7(").append(m.roleDisplay()).append(")");
        }
        sender.sendMessage("§f成员：§e" + sb);
    }

    private void list(CommandSender sender) {
        List<Guild> all = guilds.listGuilds();
        if (all.isEmpty()) {
            sender.sendMessage("§f当前没有公会");
            return;
        }
        sender.sendMessage("§6===== 公会列表（" + all.size() + "）=====");
        for (Guild g : all) {
            int count = guilds.membersOf(g.id()).size();
            sender.sendMessage("§e" + g.name() + " §7[" + g.tag() + "]§f 会长 " + g.leaderName()
                    + "§7｜" + count + " 人｜资金池 " + Money.format(g.treasuryCents()));
        }
    }

    private void reload(CommandSender sender) {
        plugin.reloadConfig();
        config.reload();
        sender.sendMessage("§a配置已重载（§7存储路径变更需重启§a）。");
        database.submit("admin-reload-audit", conn -> {
            AuditLogger.log(conn, sender.getName(), AuditLogger.ADMIN_RELOAD, null, null,
                    "config reloaded");
            return null;
        });
    }

    private void doBackup(CommandSender sender) {
        sender.sendMessage("§e正在执行备份（checkpoint + 拷贝）…");
        backup.runAsync(result -> sender.sendMessage(result
                ? "§a备份完成，详见 plugins/MCAgora/backups/"
                : "§c备份失败，查看服务器日志"));
    }

    /** 管理员发放余额（系统发放路径：串行队列 + 审计；§4.4 系统发放直接入余额）。 */
    private void grant(CommandSender sender, String[] args) {
        if (args.length != 3) {
            sender.sendMessage("§6用法：§f/gadmin grant <玩家> <金额>（如 100 或 99.50）");
            return;
        }
        OfflinePlayer target = plugin.getServer().getOfflinePlayer(args[1]);
        if (!target.hasPlayedBefore() && !target.isOnline()) {
            sender.sendMessage("§c玩家「" + args[1] + "」从未进过服");
            return;
        }
        long cents = Money.parseGold(args[2]);
        if (cents <= 0) {
            sender.sendMessage("§c金额格式错误（须为正数，2 位小数内）");
            return;
        }
        String name = target.getName() != null ? target.getName() : args[1];
        balance.grantSystemCents(target.getUniqueId(), name, cents,
                "admin grant by " + sender.getName());
        sender.sendMessage("§a已向 " + name + " 发放 " + Money.format(cents)
                + " 金币余额（走串行队列并已审计）");
    }

    private void help(CommandSender sender) {
        sender.sendMessage("§6===== /gadmin 管理命令 =====");
        sender.sendMessage("§f/gadmin create <公会名> <标签> <会长玩家> §7创建公会（§3.2 纯人工§7）");
        sender.sendMessage("§f/gadmin dissolve <公会名> §7强制解散（资金池退还会长）");
        sender.sendMessage("§f/gadmin transfer <公会名> <玩家> §7强制转让会长");
        sender.sendMessage("§f/gadmin info <公会名> §7公会详情（成员/资金/费率）");
        sender.sendMessage("§f/gadmin list §7列出全部公会");
        sender.sendMessage("§f/gadmin reload §7重载配置");
        sender.sendMessage("§f/gadmin backup §7立即备份（§11.8）");
        sender.sendMessage("§f/gadmin grant <玩家> <金额> §7管理员发放余额（P3 任务/签到上线前的基础手段）");
    }
}
