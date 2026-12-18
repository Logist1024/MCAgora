package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.util.Money;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * /gadmin（§3.10，权限 guilds.admin）：create / dissolve / transfer / info / list / reload。
 * 全量写审计日志（§3.10/§11.7）。控制台与玩家均可执行。
 */
public final class GAdminCommand implements TabExecutor {

    private final McAgoraPlugin plugin;

    public GAdminCommand(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    private String actor(CommandSender sender) {
        return sender.getName().equalsIgnoreCase("CONSOLE") ? "console" : "admin:" + sender.getName();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 0) {
            usage(sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> create(sender, args);
            case "dissolve" -> dissolve(sender, args);
            case "transfer" -> transfer(sender, args);
            case "info" -> info(sender, args);
            case "list" -> list(sender);
            case "reload" -> reload(sender);
            default -> usage(sender);
        }
        return true;
    }

    private void usage(CommandSender sender) {
        plugin.messages().send(sender, "guild.create-usage");
        plugin.messages().send(sender, "gadmin.dissolve-usage");
        plugin.messages().send(sender, "gadmin.transfer-usage");
        plugin.messages().send(sender, "gadmin.info-usage");
    }

    private void create(CommandSender sender, String[] args) {
        if (args.length < 4) {
            plugin.messages().send(sender, "guild.create-usage");
            return;
        }
        String name = args[1];
        String tag = args[2];
        String leaderName = args[3];
        if (!plugin.config().validateName(name)) {
            plugin.messages().send(sender, "guild.name-invalid",
                    plugin.config().rules().nameMin(), plugin.config().rules().nameMax());
            return;
        }
        if (!plugin.config().validateTag(tag)) {
            plugin.messages().send(sender, "guild.tag-invalid",
                    plugin.config().rules().tagMin(), plugin.config().rules().tagMax());
            return;
        }
        var leader = plugin.resolveKnownPlayer(leaderName);
        if (leader == null) {
            plugin.messages().send(sender, "guild.target-unknown");
            return;
        }
        plugin.guilds().create(actor(sender), name, tag, leader.uuid(), System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(sender, r);
                        else plugin.messages().send(sender, "error.internal");
                        if (t != null) plugin.getLogger().warning("[gadmin-create] " + t);
                        return;
                    }
                    plugin.messages().send(sender, "guild.created",
                            name, tag, r.value.leaderName());
                    var online = plugin.getServer().getPlayer(r.value.leader());
                    if (online != null) {
                        plugin.messages().send(online, "guild.created", name, tag, r.value.leaderName());
                    }
                }));
    }

    private void dissolve(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.messages().send(sender, "gadmin.dissolve-usage");
            return;
        }
        GuildSnapshot snap = plugin.cache().guildByName(args[1]);
        if (snap == null) {
            plugin.messages().send(sender, "guild.guild-not-found");
            return;
        }
        List<java.util.UUID> members = new ArrayList<>(snap.members().keySet());
        plugin.guilds().dissolve(snap.id(), actor(sender), true, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(sender, r);
                        else plugin.messages().send(sender, "error.internal");
                        if (t != null) plugin.getLogger().warning("[gadmin-dissolve] " + t);
                        return;
                    }
                    plugin.messages().send(sender, "gadmin.dissolve-success",
                            r.value.guildName(), Money.format(r.value.fundCents()), r.value.leaderName());
                    plugin.guildCommand().broadcastToUuids(members, "fund.dissolve-refund-broadcast",
                            Money.format(r.value.fundCents()), r.value.leaderName());
                }));
    }

    private void transfer(CommandSender sender, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "gadmin.transfer-usage");
            return;
        }
        GuildSnapshot snap = plugin.cache().guildByName(args[1]);
        if (snap == null) {
            plugin.messages().send(sender, "guild.guild-not-found");
            return;
        }
        var target = plugin.resolveKnownPlayer(args[2]);
        if (target == null) {
            plugin.messages().send(sender, "guild.target-unknown");
            return;
        }
        plugin.guilds().transfer(snap.id(), actor(sender), target.uuid(), true,
                        AuditLog.GADMIN_TRANSFER, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(sender, r);
                        else plugin.messages().send(sender, "error.internal");
                        if (t != null) plugin.getLogger().warning("[gadmin-transfer] " + t);
                        return;
                    }
                    plugin.messages().send(sender, "gadmin.transfer-success", snap.name(), r.value);
                    plugin.guildCommand().broadcastToUuids(
                            new ArrayList<>(snap.members().keySet()), "guild.transfer-broadcast",
                            nameOf(snap.leaderUuid()), r.value);
                }));
    }

    private String nameOf(java.util.UUID uuid) {
        var acc = plugin.cache().account(uuid);
        return acc == null ? "?" : acc.name();
    }

    private void info(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.messages().send(sender, "gadmin.info-usage");
            return;
        }
        GuildSnapshot snap = plugin.cache().guildByName(args[1]);
        if (snap == null) {
            plugin.messages().send(sender, "guild.guild-not-found");
            return;
        }
        plugin.messages().send(sender, "guild.info-header", snap.name());
        plugin.messages().send(sender, "guild.info-line", nameOf(snap.leaderUuid()),
                snap.memberCount(), plugin.config().rules().maxMembers(),
                Money.format(snap.fundCents()));
        plugin.messages().send(sender, "guild.info-created",
                plugin.formatDate(snap.createdAt()),
                plugin.config().feePermilleText(snap.officerFeePermille()),
                plugin.config().feePermilleText(snap.memberFeePermille()));
        List<String> names = new ArrayList<>();
        snap.members().values().stream()
                .sorted(java.util.Comparator
                        .comparing((dev.mcagora.cache.Views.MemberView m) -> m.role().rank())
                        .reversed().thenComparing(m -> m.name().toLowerCase()))
                .forEach(m -> names.add(m.name() + "(" + m.role().displayName() + ")"));
        plugin.messages().send(sender, "guild.member-list", String.join(", ", names));
    }

    private void list(CommandSender sender) {
        List<GuildSnapshot> all = plugin.cache().allGuilds();
        if (all.isEmpty()) {
            plugin.messages().send(sender, "gadmin.list-empty");
            return;
        }
        plugin.messages().send(sender, "gadmin.list-header", all.size());
        for (GuildSnapshot s : all) {
            plugin.messages().send(sender, "gadmin.list-line",
                    s.name(), s.tag(), nameOf(s.leaderUuid()), s.memberCount(),
                    Money.format(s.fundCents()));
        }
    }

    private void reload(CommandSender sender) {
        plugin.reloadAll();
        long now = System.currentTimeMillis();
        plugin.queue().submitTx(conn -> {
            AuditLog.write(conn, now, actor(sender), AuditLog.GADMIN_RELOAD, null, null, null);
            return dev.mcagora.util.Result.success(null);
        });
        plugin.messages().send(sender, "gadmin.reload-done");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("create", "dissolve", "transfer", "info", "list", "reload").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        }
        if (args.length == 2 && List.of("dissolve", "transfer", "info").contains(args[0].toLowerCase())) {
            return plugin.cache().allGuilds().stream()
                    .map(GuildSnapshot::name)
                    .filter(n -> n.toLowerCase().startsWith(args[1].toLowerCase())).toList();
        }
        return List.of();
    }
}
