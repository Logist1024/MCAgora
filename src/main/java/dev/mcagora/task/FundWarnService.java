package dev.mcagora.task;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.guild.Role;
import dev.mcagora.util.Money;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 资金池预警（§3.5/§3.7，Phase 1 固定阈值，Phase 2 切换动态公式）：
 * - 余额 < 预警线 → 公会频道公告（每日至多 1 次，guild_notify 表按 (公会,kind,日) 去重）；
 * - 在线会长/干部强提醒；离线者登录时提醒（每人每日至多 1 次）；
 * - 会长连续 N 天未上线 → 额外全公会"移交预警"公告（每日至多 1 次）。
 */
public final class FundWarnService {

    private final McAgoraPlugin plugin;

    public FundWarnService(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    private String today() {
        return LocalDate.now(plugin.config().timezone()).toString();
    }

    /** 周期评估（主线程调度调用）。预警线：有地块公会 = 动态（D-009）；无地块 = 兜底固定阈值。 */
    public void evaluate(long now) {
        long fallback = plugin.config().fundWarnThresholdCents();
        for (GuildSnapshot snap : plugin.cache().allGuilds()) {
            long dailyRent = plugin.land().dailyRentOfGuild(snap.id());
            long threshold = dailyRent > 0
                    ? (long) plugin.config().land().warnMultiplierDays() * dailyRent
                    : fallback;
            if (snap.fundCents() >= threshold) continue;

            markOnce(snap.id(), "FUND_WARN", () -> {
                broadcast(snap, "fund.warn-announce",
                        Money.format(snap.fundCents()), Money.format(threshold));
                // 在线会长/干部强提醒
                for (UUID u : snap.members().keySet()) {
                    Role role = snap.roleOf(u);
                    if (role == null || role.rank() < Role.OFFICER.rank()) continue;
                    Player p = Bukkit.getPlayer(u);
                    if (p != null) {
                        plugin.messages().send(p, "fund.warn-online-remind",
                                Money.format(snap.fundCents()), Money.format(threshold));
                    }
                }
            });

            // 会长失联联动（§3.5：低于预警线且会长 7 天未上线 → 全公会公告）
            var leaderAcc = plugin.cache().account(snap.leaderUuid());
            long leaderSeen = leaderAcc == null ? 0L : leaderAcc.lastSeen();
            long warnDays = plugin.config().rules().leaderOfflineWarnDays();
            if (leaderSeen < now - warnDays * 86_400_000L) {
                markOnce(snap.id(), "LEADER_OFFLINE_WARN", () ->
                        broadcast(snap, "fund.warn-leader-offline",
                                leaderSeen <= 0 ? "?" : String.valueOf((now - leaderSeen) / 86_400_000L),
                                plugin.config().rules().leaderOfflineDays()
                                        - (now - leaderSeen) / 86_400_000L));
            }
        }
    }

    /** 登录提醒：会长/干部登录且资金池低于预警线（动态线，D-009），每人每日至多 1 次。 */
    public void onJoin(Player player) {
        GuildSnapshot snap = plugin.cache().guildOf(player.getUniqueId());
        if (snap == null) return;
        Role role = snap.roleOf(player.getUniqueId());
        if (role == null || role.rank() < Role.OFFICER.rank()) return;
        long dailyRent = plugin.land().dailyRentOfGuild(snap.id());
        long threshold = dailyRent > 0
                ? (long) plugin.config().land().warnMultiplierDays() * dailyRent
                : plugin.config().fundWarnThresholdCents();
        if (snap.fundCents() >= threshold) return;
        markOnce(snap.id(), "LOGIN_WARN:" + player.getUniqueId(), () ->
                plugin.messages().send(player, "fund.warn-login-remind",
                        Money.format(snap.fundCents()), Money.format(threshold)));
    }

    /** 会长 30 天未上线自动移交检查（§3.5）。 */
    public void autoTransferCheck(long now) {
        long offlineDays = plugin.config().rules().leaderOfflineDays();
        plugin.guilds().autoTransferDue(now, offlineDays * 86_400_000L)
                .whenComplete((notices, t) -> plugin.scheduler().sync(() -> {
                    if (t != null || notices == null) {
                        if (t != null) plugin.getLogger().warning("[auto-transfer] " + t);
                        return;
                    }
                    for (var n : notices) {
                        plugin.getLogger().warning("[auto-transfer] guild=" + n.guildName()
                                + " new_leader=" + n.newLeaderName());
                        GuildSnapshot snap = plugin.cache().guild(n.guildId());
                        if (snap != null) {
                            broadcast(snap, "fund.auto-transfer-done",
                                    offlineDays, n.newLeaderName());
                        }
                    }
                }));
    }

    /** (guild, kind, day) 去重：首次插入成功才执行动作（每日至多 1 次）。 */
    private void markOnce(int guildId, String kind, Runnable action) {
        String day = today();
        plugin.queue().submitTx(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR IGNORE INTO guild_notify(guild_id, kind, day) VALUES(?,?,?)")) {
                ps.setInt(1, guildId);
                ps.setString(2, kind);
                ps.setString(3, day);
                return dev.mcagora.util.Result.success(ps.executeUpdate() == 1);
            }
        }).whenComplete((r, t) -> plugin.scheduler().sync(() -> {
            if (t == null && r != null && r.ok && Boolean.TRUE.equals(r.value)) {
                action.run();
            }
        }));
    }

    private void broadcast(GuildSnapshot snap, String key, Object... args) {
        String msg = plugin.messages().prefix() + plugin.messages().raw(key, args);
        for (UUID u : snap.members().keySet()) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) p.sendMessage(msg);
        }
    }
}
