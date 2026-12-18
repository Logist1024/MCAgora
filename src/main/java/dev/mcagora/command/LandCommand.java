package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.guild.Role;
import dev.mcagora.land.GridMath;
import dev.mcagora.land.LeaseView;
import dev.mcagora.land.LandWorld;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Set;

/**
 * /land（§5，权限 mcagora.land）：我的领地 / map 地图选地 / rent / info / renew / auto / tp。
 * 写操作全部经 LandService 串行队列；坐标统一为网格 cx,cz（0~61，决策 D-002）。
 */
public final class LandCommand implements TabExecutor {

    private static final Set<String> SUBS = Set.of(
            "map", "rent", "info", "renew", "auto", "tp");

    private final McAgoraPlugin plugin;

    public LandCommand(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        switch (sub) {
            case "" -> listMine(player);
            case "map" -> {
                GuildSnapshot guild = requireGuild(player);
                if (guild == null) return true;
                if (args.length >= 3) {
                    try {
                        plugin.landMap().openMap(player, Integer.parseInt(args[1]),
                                Integer.parseInt(args[2]));
                    } catch (NumberFormatException e) {
                        plugin.messages().send(player, "land.plot-invalid");
                    }
                } else {
                    plugin.landMap().openMap(player, 0, 0);
                }
            }
            case "rent" -> {
                if (args.length < 4) {
                    plugin.messages().send(player, "land.usage");
                    return true;
                }
                doRent(player, parseCoord(player, args[1]), parseCoord(player, args[2]),
                        parseInt(player, args[3]),
                        args.length >= 5 && args[4].equalsIgnoreCase("premium"));
            }
            case "info" -> {
                if (args.length < 3) {
                    plugin.messages().send(player, "land.usage");
                    return true;
                }
                doInfo(player, parseCoord(player, args[1]), parseCoord(player, args[2]));
            }
            case "renew" -> {
                if (args.length < 4) {
                    plugin.messages().send(player, "land.usage");
                    return true;
                }
                doRenew(player, parseCoord(player, args[1]), parseCoord(player, args[2]),
                        parseInt(player, args[3]));
            }
            case "auto" -> {
                if (args.length < 4) {
                    plugin.messages().send(player, "land.usage");
                    return true;
                }
                doAuto(player, parseCoord(player, args[1]), parseCoord(player, args[2]),
                        args[3].equalsIgnoreCase("on") || args[3].equalsIgnoreCase("true"));
            }
            case "tp" -> {
                if (args.length < 3) {
                    plugin.messages().send(player, "land.usage");
                    return true;
                }
                doTp(player, parseCoord(player, args[1]), parseCoord(player, args[2]));
            }
            default -> plugin.messages().send(player, "land.usage");
        }
        return true;
    }

    private Integer parseCoord(Player player, String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "land.plot-invalid");
            return null;
        }
    }

    private Integer parseInt(Player player, String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "land.days-invalid", 1,
                    plugin.config().land().maxPrepaidDays());
            return null;
        }
    }

    private GuildSnapshot requireGuild(Player player) {
        GuildSnapshot guild = plugin.cache().guildOf(player.getUniqueId());
        if (guild == null) plugin.messages().send(player, "land.not-in-guild");
        return guild;
    }

    private boolean officerOrAbove(Player player, GuildSnapshot guild) {
        Role role = guild.roleOf(player.getUniqueId());
        if (role == null || role.rank() < Role.OFFICER.rank()) {
            plugin.messages().send(player, "land.no-perm");
            return false;
        }
        return true;
    }

    // ---------- 我的领地 ----------

    private void listMine(Player player) {
        GuildSnapshot guild = requireGuild(player);
        if (guild == null) return;
        List<LeaseView> leases = plugin.land().leasesOfGuild(guild.id());
        plugin.messages().send(player, "land.header");
        if (leases.isEmpty()) {
            plugin.messages().send(player, "land.none");
            return;
        }
        for (LeaseView v : leases) {
            String stateKey = "land.state-" + v.state();
            String stateText = v.state().equals(LeaseView.GRACE)
                    ? plugin.messages().raw(stateKey,
                            v.graceUntilDay() == null ? "?" : v.graceUntilDay())
                    : plugin.messages().raw(stateKey);
            plugin.messages().send(player, "land.list-line", v.cx(), v.cz(),
                    v.isNormal() ? "普通" : "高级", v.paidUntilDay(), stateText,
                    v.autoRenew() ? plugin.messages().raw("land.auto-on-short")
                            : plugin.messages().raw("land.auto-off-short"));
        }
    }

    // ---------- 租地 ----------

    private void doRent(Player player, Integer cx, Integer cz, Integer days, boolean premium) {
        if (cx == null || cz == null || days == null) return;
        GuildSnapshot guild = requireGuild(player);
        if (guild == null || !officerOrAbove(player, guild)) return;
        long now = System.currentTimeMillis();
        plugin.land().rent(guild.id(), player.getUniqueId(), cx, cz, days, premium, now)
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "land.rent-success", cx, cz,
                            premium ? "高级" : "普通", days,
                            Money.format(r.value.paidCents()), r.value.paidUntilDay());
                    broadcastGuild(guild, "land.rent-broadcast", player.getName(), cx, cz,
                            premium ? "高级" : "普通", days);
                }));
    }

    // ---------- 信息 ----------

    private void doInfo(Player player, Integer cx, Integer cz) {
        if (cx == null || cz == null) return;
        int plotId = GridMath.plotId(cx, cz);
        if (plotId < 0) {
            plugin.messages().send(player, "land.plot-invalid");
            return;
        }
        LeaseView lease = plugin.land().lease(plotId);
        if (lease == null) {
            plugin.messages().send(player, "land.info-free", cx, cz);
            return;
        }
        GuildSnapshot owner = plugin.cache().guild(lease.guildId());
        plugin.messages().send(player, "land.info-line", cx, cz,
                lease.isNormal() ? "普通" : "高级",
                Money.format(plugin.config().land().rentCents(lease.tier())),
                owner == null ? "?" : owner.name());
        String stateText = lease.state().equals(LeaseView.GRACE)
                ? plugin.messages().raw("land.state-GRACE",
                        lease.graceUntilDay() == null ? "?" : lease.graceUntilDay())
                : plugin.messages().raw("land.state-" + lease.state());
        plugin.messages().send(player, "land.info-detail", stateText, lease.paidUntilDay(),
                lease.autoRenew() ? plugin.messages().raw("land.auto-on-short")
                        : plugin.messages().raw("land.auto-off-short"));
    }

    // ---------- 续租 / 自动续费 ----------

    private void doRenew(Player player, Integer cx, Integer cz, Integer days) {
        if (cx == null || cz == null || days == null) return;
        GuildSnapshot guild = requireGuild(player);
        if (guild == null || !officerOrAbove(player, guild)) return;
        int plotId = GridMath.plotId(cx, cz);
        plugin.land().renew(guild.id(), player.getUniqueId(), plotId, days,
                        System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "land.renew-success", cx, cz, days,
                            Money.format(r.value.paidCents()), r.value.paidUntilDay());
                }));
    }

    private void doAuto(Player player, Integer cx, Integer cz, boolean on) {
        if (cx == null || cz == null) return;
        GuildSnapshot guild = requireGuild(player);
        if (guild == null || !officerOrAbove(player, guild)) return;
        int plotId = GridMath.plotId(cx, cz);
        plugin.land().setAuto(guild.id(), player.getUniqueId(), plotId, on,
                        System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, on ? "land.auto-on" : "land.auto-off", cx, cz);
                }));
    }

    // ---------- 传送 ----------

    public void doTp(Player player, int cx, int cz) {
        GuildSnapshot guild = requireGuild(player);
        if (guild == null) return;
        int plotId = GridMath.plotId(cx, cz);
        LeaseView lease = plugin.land().lease(plotId);
        if (lease == null || lease.guildId() != guild.id()) {
            plugin.messages().send(player, "land.tp-no-own");
            return;
        }
        // 高级领地仅会长/干部（§5.4）
        if (!lease.isNormal()) {
            Role role = guild.roleOf(player.getUniqueId());
            if (role == null || role.rank() < Role.OFFICER.rank()) {
                plugin.messages().send(player, "land.tp-premium-no-entry");
                return;
            }
        }
        var world = plugin.landWorld();
        if (world == null) {
            plugin.messages().send(player, "error.internal");
            return;
        }
        player.teleport(LandWorld.tpPoint(world, plotId));
        plugin.messages().send(player, "land.tp-success", cx, cz);
    }

    // ---------- 公共 ----------

    private void sendFail(Player player, Result<?> r, Throwable t) {
        if (r != null && !r.ok) {
            plugin.messages().sendFail(player, r);
        } else {
            plugin.messages().send(player, "error.internal");
        }
        if (t != null) plugin.getLogger().warning("[land-cmd] " + t);
    }

    private void broadcastGuild(GuildSnapshot guild, String key, Object... args) {
        String msg = plugin.messages().prefix() + plugin.messages().raw(key, args);
        for (java.util.UUID u : guild.members().keySet()) {
            Player p = plugin.getServer().getPlayer(u);
            if (p != null) p.sendMessage(msg);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return SUBS.stream().filter(s -> s.startsWith(args[0].toLowerCase())).sorted().toList();
        }
        if (args.length == 4 && args[0].equalsIgnoreCase("rent")) {
            return List.of("premium");
        }
        if (args.length == 4 && (args[0].equalsIgnoreCase("auto"))) {
            return List.of("on", "off");
        }
        return List.of();
    }
}
