package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.guild.Role;
import dev.mcagora.land.ChunkMath;
import dev.mcagora.land.LeaseView;
import dev.mcagora.land.LandWorld;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Set;

/**
 * /land（决策 D-039/D-040/D-044）：我的领地 / map 区块地图 / rent / info / renew / auto / unrent / tp。
 * 写操作全部经 LandService 串行队列；坐标统一为区块坐标 cx,cz（可为负，1 区块 = 16×16）。
 */
public final class LandCommand implements TabExecutor {

    private static final Set<String> SUBS = Set.of(
            "map", "rent", "info", "renew", "auto", "unrent", "tp");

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
                int[] now = currentChunk(player);
                if (args.length >= 3) {
                    try {
                        plugin.landMap().openMap(player, Integer.parseInt(args[1]),
                                Integer.parseInt(args[2]));
                    } catch (NumberFormatException e) {
                        plugin.messages().send(player, "land.plot-invalid");
                    }
                } else {
                    plugin.landMap().openMap(player, now == null ? 0 : now[0],
                            now == null ? 0 : now[1]);
                }
            }
            case "rent" -> doRent(player, args);
            case "info" -> {
                int[] c = coordinatesOrDefault(player, args);
                if (c == null) return true;
                doInfo(player, c[0], c[1]);
            }
            case "renew" -> {
                int days = 1;
                if (args.length >= 2) {
                    Integer d = parseInt(player, args[1]);
                    if (d == null) return true;
                    days = d;
                }
                int[] c = coordinatesOrDefault(player, args);
                if (c == null) return true;
                doRenew(player, c[0], c[1], days);
            }
            case "auto" -> {
                if (args.length < 2) {
                    plugin.messages().send(player, "land.usage");
                    return true;
                }
                int[] c = coordinatesOrDefault(player, args);
                if (c == null) return true;
                doAuto(player, c[0], c[1],
                        args[args.length - 1].equalsIgnoreCase("on")
                                || args[args.length - 1].equalsIgnoreCase("true"));
            }
            case "unrent" -> {
                int[] c = coordinatesOrDefault(player, args);
                if (c == null) return true;
                doUnrent(player, c[0], c[1]);
            }
            case "tp" -> doTp(player, args);
            default -> plugin.messages().send(player, "land.usage");
        }
        return true;
    }

    // ---------- 坐标解析 ----------

    /** 当前所在区块（仅主世界）；不在主世界发提示并返回 null。 */
    private int[] currentChunk(Player player) {
        World w = plugin.landWorld();
        Location loc = player.getLocation();
        if (w == null || loc.getWorld() == null || !loc.getWorld().equals(w)) {
            plugin.messages().send(player, "land.not-in-world");
            return null;
        }
        return new int[]{ChunkMath.chunkOf(loc.getBlockX()), ChunkMath.chunkOf(loc.getBlockZ())};
    }

    /**
     * 解析 [cx cz] 坐标；缺省时取当前区块。sub 命令参数从 args[1] 起。
     * 支持 `info [cx cz]`、`unrent [cx cz]`、`tp [cx cz]`；`renew [天数]` 与 `auto <on|off>` 作用于当前区块。
     */
    private int[] coordinatesOrDefault(Player player, String[] args) {
        // 从参数里挑出两个连续整数作为坐标，其余（如 on/off、天数）忽略
        Integer cx = null, cz = null;
        for (int i = 1; i < args.length - 1; i++) {
            if (isInt(args[i]) && isInt(args[i + 1])
                    && !args[i].equalsIgnoreCase("on") && !args[i].equalsIgnoreCase("off")) {
                cx = Integer.parseInt(args[i]);
                cz = Integer.parseInt(args[i + 1]);
                break;
            }
        }
        if (cx != null) {
            if (!ChunkMath.valid(cx, cz)) {
                plugin.messages().send(player, "land.plot-invalid");
                return null;
            }
            return new int[]{cx, cz};
        }
        return currentChunk(player);
    }

    private static boolean isInt(String s) {
        try {
            Integer.parseInt(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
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
            plugin.messages().sendSuggest(player, "land.none", "/land map");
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

    private void doRent(Player player, String[] args) {
        int days = 1;
        boolean premium = false;
        if (args.length >= 2) {
            if (args[1].equalsIgnoreCase("premium")) {
                premium = true;
            } else {
                Integer d = parseInt(player, args[1]);
                if (d == null) return;
                days = d;
            }
        }
        if (args.length >= 3 && args[2].equalsIgnoreCase("premium")) premium = true;
        int[] c = currentChunk(player);
        if (c == null) return;
        GuildSnapshot guild = requireGuild(player);
        if (guild == null || !officerOrAbove(player, guild)) return;
        long now = System.currentTimeMillis();
        final int cx = c[0], cz = c[1];
        final int dayCount = days;
        final boolean prem = premium;
        plugin.land().rent(guild.id(), player.getUniqueId(), cx, cz, dayCount, prem, now)
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "land.rent-success", cx, cz,
                            prem ? "高级" : "普通", dayCount,
                            Money.format(r.value.paidCents()), r.value.paidUntilDay());
                    broadcastGuild(guild, "land.rent-broadcast", player.getName(), cx, cz,
                            prem ? "高级" : "普通", dayCount);
                }));
    }

    // ---------- 信息 ----------

    private void doInfo(Player player, int cx, int cz) {
        long plotKey = ChunkMath.keyOf(cx, cz);
        LeaseView lease = plugin.land().lease(plotKey);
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

    private void doRenew(Player player, int cx, int cz, int days) {
        GuildSnapshot guild = requireGuild(player);
        if (guild == null || !officerOrAbove(player, guild)) return;
        long plotKey = ChunkMath.keyOf(cx, cz);
        plugin.land().renew(guild.id(), player.getUniqueId(), plotKey, days,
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

    private void doAuto(Player player, int cx, int cz, boolean on) {
        GuildSnapshot guild = requireGuild(player);
        if (guild == null || !officerOrAbove(player, guild)) return;
        long plotKey = ChunkMath.keyOf(cx, cz);
        plugin.land().setAuto(guild.id(), player.getUniqueId(), plotKey, on,
                        System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, on ? "land.auto-on" : "land.auto-off", cx, cz);
                }));
    }

    // ---------- 主动退租 ----------

    private void doUnrent(Player player, int cx, int cz) {
        GuildSnapshot guild = requireGuild(player);
        if (guild == null || !officerOrAbove(player, guild)) return;
        long plotKey = ChunkMath.keyOf(cx, cz);
        plugin.land().unrent(guild.id(), player.getUniqueId(), plotKey,
                        System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFail(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "land.unrent-ok", cx, cz,
                            r.value.refundDays(), Money.format(r.value.refundCents()));
                    broadcastGuild(guild, "land.unrent-broadcast", player.getName(), cx, cz,
                            Money.format(r.value.refundCents()));
                }));
    }

    // ---------- 传送 ----------

    /** 传送到指定区块中心地表（GUI 调用）。 */
    public void doTp(Player player, int cx, int cz) {
        World world = plugin.landWorld();
        if (world == null || !ChunkMath.valid(cx, cz)) {
            plugin.messages().send(player, "error.internal");
            return;
        }
        if (!tpAllowed(player, cx, cz)) return;
        player.teleport(LandWorld.tpPoint(world, cx, cz));
        plugin.messages().send(player, "land.tp-success", cx, cz);
    }

    private void doTp(Player player, String[] args) {
        World world = plugin.landWorld();
        if (world == null) {
            plugin.messages().send(player, "error.internal");
            return;
        }
        int[] c = null;
        for (int i = 1; i < args.length - 1; i++) {
            if (isInt(args[i]) && isInt(args[i + 1])) {
                c = new int[]{Integer.parseInt(args[i]), Integer.parseInt(args[i + 1])};
                break;
            }
        }
        if (c == null) {
            GuildSnapshot guild = requireGuild(player);
            if (guild == null) return;
            List<LeaseView> leases = plugin.land().leasesOfGuild(guild.id());
            if (leases.isEmpty()) {
                plugin.messages().send(player, "land.tp-no-own");
                return;
            }
            LeaseView first = leases.get(0);
            c = new int[]{first.cx(), first.cz()};
        }
        if (!ChunkMath.valid(c[0], c[1])) {
            plugin.messages().send(player, "land.plot-invalid");
            return;
        }
        if (!tpAllowed(player, c[0], c[1])) return;
        player.teleport(LandWorld.tpPoint(world, c[0], c[1]));
        plugin.messages().send(player, "land.tp-success", c[0], c[1]);
    }

    /** 传送归属校验（0.6.1 / D-049）：只允许本公会已租区块；高级需会长/干部。 */
    private boolean tpAllowed(Player player, int cx, int cz) {
        GuildSnapshot guild = plugin.cache().guildOf(player.getUniqueId());
        if (guild == null) {
            plugin.messages().send(player, "land.tp-no-own");
            return false;
        }
        LeaseView lease = plugin.land().lease(ChunkMath.keyOf(cx, cz));
        if (lease == null || lease.guildId() != guild.id()) {
            plugin.messages().send(player, "land.not-owner");
            return false;
        }
        if (!lease.isNormal()) {
            Role role = guild.roleOf(player.getUniqueId());
            if (role == null || role.rank() < Role.OFFICER.rank()) {
                plugin.messages().send(player, "land.tp-premium-no-entry");
                return false;
            }
        }
        return true;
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
        if (args[0].equalsIgnoreCase("auto") && args.length == 2) {
            return List.of("on", "off");
        }
        if (args[0].equalsIgnoreCase("rent") && args.length == 3) {
            return List.of("premium");
        }
        return List.of();
    }
}
