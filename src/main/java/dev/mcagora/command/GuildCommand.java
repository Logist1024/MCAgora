package dev.mcagora.command;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.guild.Role;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /guild（别名 /g）：信息/面板、邀请、接受/拒绝、踢人、升降职、转让、退会、
 * 资金池存入、抽成设置、解散（二次确认）、公会聊天。
 * 未匹配子命令的输入视为公会频道消息（/g <消息>）。
 */
public final class GuildCommand implements TabExecutor {

    private static final Set<String> SUBS = Set.of(
            "info", "panel", "invite", "accept", "decline", "kick", "promote", "demote",
            "transfer", "leave", "deposit", "fee", "dissolve", "chat");

    private final McAgoraPlugin plugin;
    /** 解散二次确认：uuid → 确认有效期截止时刻。 */
    private final Map<UUID, Long> dissolveConfirms = new ConcurrentHashMap<>();

    public GuildCommand(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            plugin.messages().send(sender, "balance.no-player");
            return true;
        }
        if (args.length == 0) {
            openPanelOrHint(player);
            return true;
        }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "info" -> showInfo(player);
            case "panel" -> openPanelOrHint(player);
            case "invite" -> {
                if (args.length >= 2) doInvite(player, args[1]);
                else beginInvitePrompt(player);
            }
            case "accept" -> doAccept(player, args.length >= 2 ? args[1] : null);
            case "decline" -> doDecline(player, args.length >= 2 ? args[1] : null);
            case "kick" -> {
                if (args.length >= 2) doKick(player, args[1]);
                else plugin.messages().send(player, "guild.kick-usage");
            }
            case "promote" -> {
                if (args.length >= 2) doPromote(player, args[1]);
                else plugin.messages().send(player, "guild.promote-usage");
            }
            case "demote" -> {
                if (args.length >= 2) doDemote(player, args[1]);
                else plugin.messages().send(player, "guild.demote-usage");
            }
            case "transfer" -> {
                if (args.length >= 2) doTransfer(player, args[1]);
                else plugin.messages().send(player, "guild.transfer-usage");
            }
            case "leave" -> doLeave(player);
            case "deposit" -> {
                if (args.length >= 2) doDeposit(player, args[1]);
                else beginDepositPrompt(player);
            }
            case "fee" -> {
                if (args.length >= 3) doFee(player, args[1], args[2]);
                else beginFeePrompt(player);
            }
            case "dissolve" -> doDissolve(player, args.length >= 2 ? args[1] : null);
            case "chat" -> {
                if (args.length >= 2) doChat(player, join(args, 1));
                else plugin.messages().send(player, "guild.chat-no-guild");
            }
            default -> {
                // 未匹配子命令 → 公会频道消息
                doChat(player, join(args, 0));
            }
        }
        return true;
    }

    private static String join(String[] args, int from) {
        return String.join(" ", List.of(args).subList(from, args.length));
    }

    private void openPanelOrHint(Player player) {
        GuildSnapshot snap = plugin.cache().guildOf(player.getUniqueId());
        if (snap == null) {
            plugin.messages().send(player, "guild.not-in");
            return;
        }
        plugin.gui().openMain(player, snap.id(), 0);
    }

    // ---------- 信息 ----------

    private void showInfo(Player player) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        String leaderName = nameOf(snap.leaderUuid());
        plugin.messages().send(player, "guild.info-header", snap.name(), snap.tag());
        plugin.messages().send(player, "guild.info-line", leaderName,
                snap.memberCount(), plugin.config().rules().maxMembers(),
                Money.format(snap.fundCents()));
        plugin.messages().send(player, "guild.info-created",
                plugin.formatDate(snap.createdAt()),
                plugin.config().feePermilleText(snap.officerFeePermille()),
                plugin.config().feePermilleText(snap.memberFeePermille()));
        List<String> names = new ArrayList<>();
        snap.members().values().stream()
                .sorted(Comparator.comparing((dev.mcagora.cache.Views.MemberView m) -> m.role().rank())
                        .reversed().thenComparing(m -> m.name().toLowerCase()))
                .forEach(m -> names.add(m.name() + "(" + m.role().displayName() + ")"));
        plugin.messages().send(player, "guild.member-list", String.join(", ", names));
    }

    private String nameOf(UUID uuid) {
        var acc = plugin.cache().account(uuid);
        return acc == null ? "?" : acc.name();
    }

    private GuildSnapshot requireGuild(Player player) {
        GuildSnapshot snap = plugin.cache().guildOf(player.getUniqueId());
        if (snap == null) plugin.messages().send(player, "guild.not-in");
        return snap;
    }

    private UUID resolveTarget(String name) {
        Player online = plugin.getServer().getPlayerExact(name);
        if (online != null) return online.getUniqueId();
        var acc = plugin.cache().accountByName(name);
        return acc == null ? null : acc.uuid();
    }

    private boolean requireLeaderOrOfficer(Player player, GuildSnapshot snap) {
        Role role = snap.roleOf(player.getUniqueId());
        if (role == null || role.rank() < Role.OFFICER.rank()) {
            plugin.messages().send(player, "guild.invite-no-perm");
            return false;
        }
        return true;
    }

    // ---------- 邀请 ----------

    public void doInvite(Player player, String targetName) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null || !requireLeaderOrOfficer(player, snap)) return;
        UUID target = resolveTarget(targetName);
        if (target == null) {
            plugin.messages().send(player, "guild.target-unknown");
            return;
        }
        plugin.guilds().invite(snap.id(), player.getUniqueId(), target, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.invite-sent", targetName, r.value.expireMinutes());
                    Player online = plugin.getServer().getPlayer(target);
                    if (online != null) {
                        plugin.messages().send(online, "guild.invite-received",
                                player.getName(), r.value.guildName(), r.value.expireMinutes());
                    }
                }));
    }

    public void beginInvitePrompt(Player player) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        if (!requireLeaderOrOfficer(player, snap)) return;
        plugin.prompts().begin(player.getUniqueId(), new Prompts.Prompt(
                Prompts.Type.INVITE, snap.id(), null, System.currentTimeMillis() + 30_000));
        player.closeInventory();
        plugin.messages().send(player, "guild.invite-usage");
    }

    // ---------- 接受 / 拒绝 ----------

    public void doAccept(Player player, String guildName) {
        Integer preferred = null;
        if (guildName != null) {
            for (var v : plugin.cache().invitesOf(player.getUniqueId())) {
                if (v.guildName().equalsIgnoreCase(guildName)) {
                    preferred = v.guildId();
                    break;
                }
            }
            if (preferred == null) {
                plugin.messages().send(player, "guild.invite-none");
                return;
            }
        }
        UUID uuid = player.getUniqueId();
        final Integer guildId = preferred;
        plugin.guilds().accept(uuid, guildId, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.invite-accepted",
                            r.value.guildName(), r.value.memberCount(),
                            plugin.config().rules().maxMembers());
                    broadcastToGuild(r.value.guildName(), "guild.invite-accepted-broadcast",
                            player.getName());
                }));
    }

    public void doDecline(Player player, String guildName) {
        Integer preferred = null;
        if (guildName != null) {
            for (var v : plugin.cache().invitesOf(player.getUniqueId())) {
                if (v.guildName().equalsIgnoreCase(guildName)) {
                    preferred = v.guildId();
                    break;
                }
            }
            if (preferred == null) {
                plugin.messages().send(player, "guild.invite-none");
                return;
            }
        }
        UUID uuid = player.getUniqueId();
        final Integer guildId = preferred;
        plugin.guilds().decline(uuid, guildId, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.invite-declined");
                    broadcastToGuild(r.value, "guild.invite-declined-broadcast", player.getName());
                }));
    }

    // ---------- 踢人 / 升降职 / 转让 / 退会 ----------

    public void doKick(Player player, String targetName) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        UUID target = resolveTarget(targetName);
        if (target == null) {
            plugin.messages().send(player, "guild.target-unknown");
            return;
        }
        doKickByUuid(player, target);
    }

    public void doKickByUuid(Player player, UUID target) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        plugin.guilds().kick(snap.id(), player.getUniqueId(), target, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.kick-success", r.value);
                    broadcastToGuild(snap.name(), "guild.kick-broadcast", r.value);
                    Player kicked = plugin.getServer().getPlayer(target);
                    if (kicked != null) {
                        plugin.messages().send(kicked, "guild.kick-cooldown-notify",
                                plugin.config().rules().kickCooldownMillis() / 3_600_000L);
                    }
                    plugin.gui().refreshIfViewing(player);
                }));
    }

    public void doPromote(Player player, String targetName) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        UUID target = resolveTarget(targetName);
        if (target == null) {
            plugin.messages().send(player, "guild.target-unknown");
            return;
        }
        doPromoteByUuid(player, target);
    }

    public void doPromoteByUuid(Player player, UUID target) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        plugin.guilds().promote(snap.id(), player.getUniqueId(), target, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.promote-success", r.value);
                    plugin.gui().refreshIfViewing(player);
                }));
    }

    public void doDemote(Player player, String targetName) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        UUID target = resolveTarget(targetName);
        if (target == null) {
            plugin.messages().send(player, "guild.target-unknown");
            return;
        }
        doDemoteByUuid(player, target);
    }

    public void doDemoteByUuid(Player player, UUID target) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        plugin.guilds().demote(snap.id(), player.getUniqueId(), target, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.demote-success", r.value);
                    plugin.gui().refreshIfViewing(player);
                }));
    }

    public void doTransfer(Player player, String targetName) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        UUID target = resolveTarget(targetName);
        if (target == null) {
            plugin.messages().send(player, "guild.target-unknown");
            return;
        }
        doTransferByUuid(player, target);
    }

    public void doTransferByUuid(Player player, UUID target) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        plugin.guilds().transfer(snap.id(), player.getUniqueId().toString(), target,
                        false, dev.mcagora.audit.AuditLog.GUILD_TRANSFER, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.transfer-success", r.value);
                    broadcastToGuild(snap.name(), "guild.transfer-broadcast",
                            player.getName(), r.value);
                    plugin.gui().refreshIfViewing(player);
                }));
    }

    public void doLeave(Player player) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        plugin.guilds().leave(snap.id(), player.getUniqueId(), System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.leave-success");
                    broadcastToGuild(snap.name(), "guild.leave-broadcast", r.value);
                    if (plugin.gui().isViewing(player)) player.closeInventory();
                }));
    }

    // ---------- 资金池存入（§3.7 存入即属公会、不可提取） ----------

    public void doDeposit(Player player, String amountStr) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        long cents;
        try {
            cents = Money.parseCents(amountStr.trim());
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "guild.deposit-invalid");
            return;
        }
        if (cents <= 0) {
            plugin.messages().send(player, "guild.deposit-invalid");
            return;
        }
        plugin.guilds().donate(snap.id(), player.getUniqueId(), cents, System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.deposit-success",
                            Money.format(cents), Money.format(r.value.newFundCents()));
                    broadcastToGuild(snap.name(), "guild.deposit-broadcast",
                            player.getName(), Money.format(cents));
                    plugin.gui().refreshIfViewing(player);
                }));
    }

    public void beginDepositPrompt(Player player) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        plugin.prompts().begin(player.getUniqueId(), new Prompts.Prompt(
                Prompts.Type.DEPOSIT, snap.id(), null, System.currentTimeMillis() + 30_000));
        player.closeInventory();
        plugin.messages().send(player, "guild.deposit-usage");
    }

    // ---------- 抽成费率（仅会长；0~5% 步进 0.001） ----------

    public void doFee(Player player, String which, String rateStr) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        boolean officer;
        if ("officer".equalsIgnoreCase(which)) officer = true;
        else if ("member".equalsIgnoreCase(which)) officer = false;
        else {
            plugin.messages().send(player, "guild.fee-usage");
            return;
        }
        int permille;
        try {
            permille = Money.parsePermille(rateStr.trim());
        } catch (NumberFormatException e) {
            plugin.messages().send(player, "guild.fee-invalid");
            return;
        }
        plugin.guilds().setFee(snap.id(), player.getUniqueId(), officer, permille,
                        System.currentTimeMillis())
                .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || r == null || !r.ok) {
                        sendFailOrInternal(player, r, t);
                        return;
                    }
                    plugin.messages().send(player, "guild.fee-success",
                            officer ? "干部" : "成员",
                            plugin.config().feePermilleText(r.value));
                }));
    }

    public void beginFeePrompt(Player player) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null || snap.roleOf(player.getUniqueId()) != Role.LEADER) {
            if (snap != null) plugin.messages().send(player, "guild.fee-no-perm");
            return;
        }
        plugin.prompts().begin(player.getUniqueId(), new Prompts.Prompt(
                Prompts.Type.FEE, snap.id(), null, System.currentTimeMillis() + 60_000));
        player.closeInventory();
        plugin.messages().send(player, "guild.fee-usage");
    }

    // ---------- 解散（二次确认；资金池退还会长，§3.7） ----------

    public void doDissolve(Player player, String second) {
        GuildSnapshot snap = requireGuild(player);
        if (snap == null) return;
        if (snap.roleOf(player.getUniqueId()) != Role.LEADER) {
            plugin.messages().send(player, "guild.dissolve-no-perm");
            return;
        }
        long now = System.currentTimeMillis();
        if ("confirm".equalsIgnoreCase(second)) {
            Long expiry = dissolveConfirms.remove(player.getUniqueId());
            if (expiry == null || expiry < now) {
                plugin.messages().send(player, "guild.dissolve-cancelled");
                return;
            }
            List<UUID> members = new ArrayList<>(snap.members().keySet());
            plugin.guilds().dissolve(snap.id(), player.getUniqueId().toString(), false, now)
                    .whenComplete((r, t) -> plugin.scheduler().sync(() -> {
                        if (t != null || r == null || !r.ok) {
                            sendFailOrInternal(player, r, t);
                            return;
                        }
                        String msg = plugin.messages().raw("guild.dissolve-success",
                                r.value.guildName(), Money.format(r.value.fundCents()), r.value.leaderName());
                        for (UUID u : members) {
                            Player p = plugin.getServer().getPlayer(u);
                            if (p != null) p.sendMessage(plugin.messages().prefix() + msg);
                        }
                        // 名下领地收回（决策 D-007：解散即释放，清容器后回自由池）
                        final int dissolvedGuildId = snap.id();
                        plugin.land().releaseByGuild(dissolvedGuildId,
                                        player.getUniqueId().toString(), now)
                                .thenAccept(plots -> {
                                    for (int plot : plots) {
                                        dev.mcagora.land.LandReleaseFlow.clearAndComplete(plugin, plot);
                                    }
                                });
                        if (plugin.gui().isViewing(player)) player.closeInventory();
                    }));
            return;
        }
        dissolveConfirms.put(player.getUniqueId(), now + 60_000);
        plugin.messages().send(player, "guild.dissolve-confirm",
                snap.name(), Money.format(snap.fundCents()));
    }

    // ---------- 公会聊天（§3.3 专属频道） ----------

    public void doChat(Player player, String message) {
        GuildSnapshot snap = plugin.cache().guildOf(player.getUniqueId());
        if (snap == null) {
            plugin.messages().send(player, "guild.chat-no-guild");
            return;
        }
        String clean = message.trim();
        if (clean.isEmpty()) return;
        String formatted = plugin.messages().raw("guild.chat-format",
                snap.tag(), player.getName(), clean);
        for (UUID u : snap.members().keySet()) {
            Player p = plugin.getServer().getPlayer(u);
            if (p != null) p.sendMessage(formatted);
        }
    }

    // ---------- 公共 ----------

    private void sendFailOrInternal(Player player, Result<?> r, Throwable t) {
        if (r != null && !r.ok) {
            plugin.messages().sendFail(player, r);
        } else {
            plugin.messages().send(player, "error.internal");
        }
        if (t != null) {
            plugin.getLogger().warning("[guild-cmd] " + t);
        }
    }

    private void broadcastToGuild(String guildName, String key, Object... args) {
        GuildSnapshot snap = plugin.cache().guildByName(guildName);
        if (snap == null) return;
        String msg = plugin.messages().raw(key, args);
        for (UUID u : snap.members().keySet()) {
            Player p = plugin.getServer().getPlayer(u);
            if (p != null) p.sendMessage(plugin.messages().prefix() + msg);
        }
    }

    void broadcastToUuids(List<UUID> uuids, String key, Object... args) {
        String msg = plugin.messages().prefix() + plugin.messages().raw(key, args);
        for (UUID u : uuids) {
            Player p = plugin.getServer().getPlayer(u);
            if (p != null) p.sendMessage(msg);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (!(sender instanceof Player player)) return List.of();
        if (args.length == 1) {
            return SUBS.stream().filter(s -> s.startsWith(args[0].toLowerCase())).sorted().toList();
        }
        String sub = args[0].toLowerCase();
        if (args.length == 2 && List.of("invite", "kick", "promote", "demote", "transfer").contains(sub)) {
            GuildSnapshot snap = plugin.cache().guildOf(player.getUniqueId());
            if (snap == null) return List.of();
            return snap.members().values().stream()
                    .map(dev.mcagora.cache.Views.MemberView::name)
                    .filter(n -> n.toLowerCase().startsWith(args[1].toLowerCase()))
                    .sorted().toList();
        }
        if (args.length == 2 && sub.equals("fee")) {
            return List.of("officer", "member");
        }
        if (args.length == 2 && (sub.equals("accept") || sub.equals("decline"))) {
            return plugin.cache().invitesOf(player.getUniqueId()).stream()
                    .map(dev.mcagora.cache.Views.InviteView::guildName).toList();
        }
        return List.of();
    }
}
