package dev.mcagora.land;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;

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
            LeaseView lease = n.plotKey() >= 0 ? plugin.land().lease(n.plotKey()) : null;
            Rendered rendered = renderNotice(n.kind(), n.plotKey(), lease, sustainDays(plugin, lease));
            if (rendered == null) continue; // 未知种类/快照缺失：宁可不发，也不发残缺文案
            String msg = plugin.messages().prefix()
                    + plugin.messages().raw(rendered.key(), rendered.args().toArray());
            for (UUID member : guild.members().keySet()) {
                Player p = Bukkit.getPlayer(member);
                if (p != null) p.sendMessage(msg);
            }
        }
    }

    /**
     * 指定收件人派发（用于“解散公会”：此时公会已从缓存移除，不能依赖 cache.guild）。
     * 仅用于释放类通知（{@code NOTIFY_RELEASE} 不依赖租约快照）。
     */
    public static void dispatchTo(McAgoraPlugin plugin, List<LandService.LandNotice> notices,
                                  java.util.Collection<UUID> recipients) {
        if (notices == null || notices.isEmpty() || recipients == null || recipients.isEmpty()) return;
        for (LandService.LandNotice n : notices) {
            Rendered rendered = renderNotice(n.kind(), n.plotKey(), null, 0);
            if (rendered == null) continue;
            String msg = plugin.messages().prefix()
                    + plugin.messages().raw(rendered.key(), rendered.args().toArray());
            for (UUID member : recipients) {
                Player p = Bukkit.getPlayer(member);
                if (p != null) p.sendMessage(msg);
            }
        }
    }

    /** 自动续费模式下资金池可支撑的天数（§8.8；无租约/无租金为 0）。 */
    private static long sustainDays(McAgoraPlugin plugin, LeaseView lease) {
        if (lease == null) return 0;
        GuildSnapshot owner = plugin.cache().guild(lease.guildId());
        long fund = owner == null ? 0 : owner.fundCents();
        long rent = plugin.land().dailyRentOfGuild(lease.guildId());
        return rent <= 0 ? 0 : fund / rent;
    }

    /** 渲染结果：文案键 + 按序实参（与 messages.yml 占位符一一对应，见 LandNotifierRenderTest）。 */
    public record Rendered(String key, List<Object> args) {}

    /** 通知种类前缀：kind 以 "前缀:区块key" 编码（"LAND_RELEASE:130" → "LAND_RELEASE:"）。 */
    public static String kindBase(String kind) {
        int idx = kind.indexOf(':');
        return idx >= 0 ? kind.substring(0, idx + 1) : kind;
    }

    /**
     * 纯渲染（无 Bukkit，可单测）：种类 + 区块 key + 租约快照 → 文案键与实参；未知种类返回 null。
     * 区块坐标取自 key（释放通知发出时租约行可能已删除，不能依赖快照）。
     */
    public static Rendered renderNotice(String kind, long plotKey, LeaseView lease, long sustainDays) {
        if (plotKey < 0) return null;
        int cx = ChunkMath.cxOf(plotKey);
        int cz = ChunkMath.czOf(plotKey);
        switch (kindBase(kind)) {
            case LandService.NOTIFY_EXPIRE_2 -> {
                return expireNotice(lease, cx, cz, 2, sustainDays);
            }
            case LandService.NOTIFY_EXPIRE_1 -> {
                return expireNotice(lease, cx, cz, 1, sustainDays);
            }
            case LandService.NOTIFY_GRACE -> {
                if (lease == null) return null;
                String until = lease.graceUntilDay() == null ? "?" : lease.graceUntilDay();
                return new Rendered(lease.autoRenew() ? "land.notify-grace" : "land.notify-grace-manual",
                        List.<Object>of(cx, cz, until));
            }
            case LandService.NOTIFY_RELEASE -> {
                return new Rendered("land.notify-release", List.<Object>of(cx, cz));
            }
            default -> {
                return null;
            }
        }
    }

    /** 到期/余额可支撑预警（自动续费模式 = 资金可支撑天数，§8.8）。 */
    private static Rendered expireNotice(LeaseView lease, int cx, int cz, int days, long sustainDays) {
        if (lease == null) return null;
        if (lease.autoRenew()) {
            return new Rendered("land.notify-expire-auto",
                    List.<Object>of(cx, cz, days, lease.paidUntilDay(), sustainDays));
        }
        return new Rendered("land.notify-expire-manual",
                List.<Object>of(cx, cz, days, lease.paidUntilDay()));
    }
}
