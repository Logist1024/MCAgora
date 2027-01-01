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
 * /gadmin（§3.10，权限 guilds.admin）：create / dissolve / transfer / info / list / reload
 * + landinfo / landrelease / landlist（区块领地） + giveitem（特殊物品发放）。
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
            // Phase 2 领地管理扩展（§3.10 扩展；释放写审计）
            case "landinfo" -> landInfo(sender, args);
            case "landrelease" -> landRelease(sender, args);
            case "landlist" -> landList(sender, args);
            // Phase 4 特殊物品发放（活动奖励；限量品同样扣额度并审计）
            case "giveitem" -> giveItem(sender, args);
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
                    // 名下领地收回（决策 D-043：直接删租约回自由池，不清容器）
                    plugin.land().releaseByGuildDetailed(snap.id(), actor(sender),
                                    System.currentTimeMillis())
                            .thenAccept(o -> plugin.scheduler().sync(() ->
                                    dev.mcagora.land.LandNotifier.dispatchTo(
                                            plugin, o.notices(), members)));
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
        plugin.messages().send(sender, "guild.info-header", snap.name(), snap.tag());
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
        try {
            plugin.reloadAll();
        } catch (IllegalStateException ex) {
            plugin.messages().send(sender, "gadmin.reload-failed");
            return;
        }
        String admin = actor(sender);
        long now = System.currentTimeMillis();
        plugin.queue().submitTx(conn -> {
            AuditLog.write(conn, now, admin, AuditLog.GADMIN_RELOAD, null, null, null);
            return dev.mcagora.util.Result.success(null);
        });
        plugin.messages().send(sender, "gadmin.reload-done");
    }

    // ---------- 领地管理扩展（Phase 2） ----------

    /** /gadmin landinfo <cx> <cz>：查看区块租约详情。 */
    private void landInfo(CommandSender sender, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "land.gadmin-usage");
            return;
        }
        int cx, cz;
        try {
            cx = Integer.parseInt(args[1]);
            cz = Integer.parseInt(args[2]);
        } catch (NumberFormatException e) {
            plugin.messages().send(sender, "land.plot-invalid");
            return;
        }
        if (!dev.mcagora.land.ChunkMath.valid(cx, cz)) {
            plugin.messages().send(sender, "land.plot-invalid");
            return;
        }
        long plotKey = dev.mcagora.land.ChunkMath.keyOf(cx, cz);
        var lease = plugin.land().lease(plotKey);
        if (lease == null) {
            plugin.messages().send(sender, "land.info-free", cx, cz);
            return;
        }
        var owner = plugin.cache().guild(lease.guildId());
        plugin.messages().send(sender, "land.info-line", lease.cx(), lease.cz(),
                lease.isNormal() ? "普通" : "高级",
                Money.format(plugin.config().land().rentCents(lease.tier())),
                owner == null ? "?" : owner.name());
        plugin.messages().send(sender, "land.info-detail", stateText(lease.state()),
                lease.paidUntilDay(), autoText(lease.autoRenew()));
    }

    /** /gadmin landrelease <cx> <cz>：强制释放（审计 GADMIN_LAND_RELEASE；不清容器）。 */
    private void landRelease(CommandSender sender, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "land.gadmin-usage");
            return;
        }
        int cx, cz;
        try {
            cx = Integer.parseInt(args[1]);
            cz = Integer.parseInt(args[2]);
        } catch (NumberFormatException e) {
            plugin.messages().send(sender, "land.plot-invalid");
            return;
        }
        if (!dev.mcagora.land.ChunkMath.valid(cx, cz)) {
            plugin.messages().send(sender, "land.plot-invalid");
            return;
        }
        long plotKey = dev.mcagora.land.ChunkMath.keyOf(cx, cz);
        plugin.land().releaseByAdmin(plotKey, actor(sender), System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(sender, r);
                        else plugin.messages().send(sender, "error.internal");
                        if (t != null) plugin.getLogger().warning("[gadmin-landrelease] " + t);
                        return;
                    }
                    plugin.messages().send(sender, "land.gadmin-release-done", cx, cz);
                    // 与日结释放同一文案，发给公会在线成员（D-033）
                    dev.mcagora.land.LandNotifier.dispatch(plugin, r.value.notices());
                }));
    }

    /** /gadmin landlist <公会名>：列出公会名下地块。 */
    private void landList(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.messages().send(sender, "land.gadmin-usage");
            return;
        }
        GuildSnapshot snap = plugin.cache().guildByName(args[1]);
        if (snap == null) {
            plugin.messages().send(sender, "guild.guild-not-found");
            return;
        }
        var leases = plugin.land().leasesOfGuild(snap.id());
        if (leases.isEmpty()) {
            plugin.messages().send(sender, "land.gadmin-list-empty");
            return;
        }
        plugin.messages().send(sender, "land.header");
        for (var v : leases) {
            plugin.messages().send(sender, "land.list-line", v.cx(), v.cz(),
                    v.isNormal() ? "普通" : "高级", v.paidUntilDay(), stateText(v.state()),
                    autoText(v.autoRenew()));
        }
    }

    /** /gadmin giveitem <玩家> <物品id> [数量]：特殊物品活动奖励发放。 */
    private void giveItem(CommandSender sender, String[] args) {
        if (args.length < 3) {
            plugin.messages().send(sender, "special.give-usage");
            return;
        }
        var target = plugin.resolveKnownPlayer(args[1]);
        if (target == null) {
            plugin.messages().send(sender, "guild.target-unknown");
            return;
        }
        int qty = 1;
        if (args.length >= 4) {
            try {
                qty = Integer.parseInt(args[3]);
                if (qty < 1 || qty > 512 || args.length > 4) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                plugin.messages().send(sender, "special.give-usage");
                return;
            }
        }
        final int qtyF = qty;
        plugin.specials().giveAdmin(target.uuid(), args[2].toLowerCase(Locale.ROOT), qtyF,
                        actor(sender), System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        if (r != null && !r.ok) plugin.messages().sendFail(sender, r);
                        else plugin.messages().send(sender, "error.internal");
                        if (t != null) plugin.getLogger().warning("[gadmin-giveitem] " + t);
                        return;
                    }
                    String itemName = args[2];
                    var sEntry = plugin.specialCatalog().entry(args[2].toLowerCase(Locale.ROOT));
                    if (sEntry != null) itemName = plainName(sEntry.name());
                    plugin.messages().send(sender, "special.give-done", itemName, qtyF, args[1]);
                    dev.mcagora.market.DeliveryFlow.pump(plugin);
                }));
    }

    private static String stateText(String state) {
        if (state == null) return "?";
        return switch (state) {
            case "ACTIVE" -> "正常";
            case "GRACE" -> "宽限";
            case "RELEASING" -> "释放中";
            default -> state;
        };
    }

    private static String autoText(boolean auto) {
        return auto ? "开" : "关";
    }

    private static String plainName(String s) {
        return s == null ? "" : s.replaceAll("§[0-9a-fk-or]", "")
                .replaceAll("&[0-9a-fk-or]", "");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("create", "dissolve", "transfer", "info", "list", "reload",
                            "landinfo", "landrelease", "landlist", "giveitem").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase())).toList();
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("giveitem")) {
            return plugin.specialCatalog().all().stream()
                    .map(dev.mcagora.special.SpecialCatalog.Entry::id)
                    .filter(s -> s.startsWith(args[2].toLowerCase())).toList();
        }
        if (args.length == 2 && List.of("dissolve", "transfer", "info", "landlist")
                .contains(args[0].toLowerCase())) {
            return plugin.cache().allGuilds().stream()
                    .map(GuildSnapshot::name)
                    .filter(n -> n.toLowerCase().startsWith(args[1].toLowerCase())).toList();
        }
        return List.of();
    }
}
