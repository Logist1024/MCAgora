package dev.mcagora.land;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.util.DayKey;
import dev.mcagora.util.Money;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * 领地通知派发（§5.5/§8.8，决策 D-010）：日结事务提交后、主线程上把新增通知
 * 推送给在线公会成员；离线成员登录时由 PlayerListener 按租约现状补提醒（每人每日 1 次）。
 * 通知的"是否发过"以 guild_notify 按日去重为准（去重发生在 LandService 事务内）。
 */
public final class LandNotifier {

    private LandNotifier() {}

    /** 主线程调用（scheduler().sync 之后）。 */
    public static void dispatch(McAgoraPlugin plugin, List<LandService.LandNotice> notices) {
        for (LandService.LandNotice n : notices) {
            GuildSnapshot guild = plugin.cache().guild(n.guildId());
            if (guild == null) continue; // 已解散公会不再推送
            String msg = plugin.messages().prefix() + render(plugin, n);
            if (msg == null) continue;
            for (java.util.UUID member : guild.members().keySet()) {
                Player p = Bukkit.getPlayer(member);
                if (p != null) p.sendMessage(msg);
            }
        }
    }

    /** kind → 文案与参数（需要租约快照；地块已被删行时跳过）。 */
    private static String render(McAgoraPlugin plugin, LandService.LandNotice n) {
        LeaseView lease = plugin.land().lease(n.plotId());
        if (lease == null) return null;
        String pos = "(" + lease.cx() + ", " + lease.cz() + ")";
        switch (n.kind()) {
            case LandService.NOTIFY_EXPIRE_2 -> {
                return expireRender(plugin, lease, pos, 2);
            }
            case LandService.NOTIFY_EXPIRE_1 -> {
                return expireRender(plugin, lease, pos, 1);
            }
            case LandService.NOTIFY_GRACE -> {
                return plugin.messages().raw("land.notify-grace", pos,
                        lease.graceUntilDay() == null ? "?" : lease.graceUntilDay());
            }
            case LandService.NOTIFY_RELEASE -> {
                return plugin.messages().raw("land.notify-release", pos);
            }
            default -> {
                return null;
            }
        }
    }

    /** 到期/余额可支撑预警（自动续费模式 = 资金可支撑天数，§8.8）。 */
    private static String expireRender(McAgoraPlugin plugin, LeaseView lease, String pos, int days) {
        if (lease.autoRenew()) {
            long fund = plugin.cache().guild(lease.guildId()) == null
                    ? 0 : plugin.cache().guild(lease.guildId()).fundCents();
            long rent = plugin.land().dailyRentOfGuild(lease.guildId());
            long sustain = rent <= 0 ? 0 : fund / rent;
            return plugin.messages().raw("land.notify-expire-auto", pos, days,
                    lease.paidUntilDay(), sustain);
        }
        return plugin.messages().raw("land.notify-expire-manual", pos, days, lease.paidUntilDay());
    }
}
