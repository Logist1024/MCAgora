package com.mcagora.guild;

import com.mcagora.audit.AuditLogger;
import com.mcagora.core.ConfigManager;
import com.mcagora.economy.BalanceService;
import com.mcagora.economy.Money;
import com.mcagora.storage.Database;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 资金池服务（§3.7 / §8.2）：
 *
 * <ul>
 *   <li><b>存入即属公会、不可提取</b>：P1 唯一入口是 {@link #deposit}；唯一出口是解散退还
 *       （在 GuildService.doDisband 事务内完成）——本类不提供任何提取通道；</li>
 *   <li><b>余额预警</b>：余额 &lt; 预警线（默认 360 金币 = 3 天满配领地租金）时：
 *       公会频道公告（每日至多 1 次）+ 在线会长/干部强提醒 + 离线者登录时提醒。</li>
 * </ul>
 */
public final class TreasuryService {

    private final JavaPlugin plugin;
    private final Database db;
    private final ConfigManager config;
    private final GuildService guildService;
    private final BalanceService balance;

    public TreasuryService(JavaPlugin plugin, Database db, ConfigManager config,
                           GuildService guildService, BalanceService balance) {
        this.plugin = plugin;
        this.db = db;
        this.config = config;
        this.guildService = guildService;
        this.balance = balance;
    }

    /** 存入结果。 */
    public record Result(boolean success, String message) {
    }

    /**
     * 向公会资金池存入（全员可执行，§3.4）。
     * 事务：扣个人余额（不足回滚）→ 加公会资金池 → 审计。存入不可提取（无任何出口命令）。
     *
     * @param cents 指定金额（分）；0 表示存入全部余额
     */
    public Result deposit(UUID uuid, String name, long cents) {
        GuildService.Membership ms;
        try {
            ms = guildService.requireMembership(uuid);
        } catch (GuildService.GuildRuleException e) {
            return new Result(false, e.getMessage());
        }
        try {
            long[] out = db.submitSync("treasury-deposit", conn -> {
                long balanceCents = balance.balanceOf(conn, uuid);
                long amount = cents == 0 ? balanceCents : cents;
                if (amount <= 0) {
                    throw new SQLException("RULE:没有可存入的余额");
                }
                if (amount > balanceCents) {
                    throw new SQLException("RULE:余额不足（当前 " + Money.format(balanceCents)
                            + "，请求 " + Money.format(amount) + "）");
                }
                // 扣个人余额（负数调整，扣后为负则异常回滚）
                balance.adjustBalance(conn, uuid, name, -amount);
                // 加公会资金池
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE guilds SET treasury_cents = treasury_cents + ? WHERE id=?")) {
                    ps.setLong(1, amount);
                    ps.setLong(2, ms.guild().id());
                    ps.executeUpdate();
                }
                AuditLogger.log(conn, name, AuditLogger.TREASURY_DEPOSIT, amount, ms.guild().name(),
                        "存入/捐献（不可提取）");
                long treasuryAfter = treasuryOf(conn, ms.guild().id());
                return new long[]{amount, treasuryAfter};
            });
            // 存入后立即检查预警（低于线则提醒——刚存入还低于线的场景）
            checkWarningAfterChange(ms.guild().id());
            return new Result(true, "已向公会「" + ms.guild().name() + "」资金池存入 "
                    + Money.format(out[0]) + " 金币（当前资金池 " + Money.format(out[1])
                    + "，存入即属公会、不可提取）");
        } catch (SQLException e) {
            String msg = e.getMessage();
            if (msg != null && msg.startsWith("RULE:")) {
                return new Result(false, msg.substring(5));
            }
            plugin.getLogger().log(Level.WARNING, "资金池存入事务失败: " + name, e);
            return new Result(false, "存入失败：系统繁忙（事务已回滚），请稍后再试");
        }
    }

    /** 资金池余额（分）。 */
    public long treasuryOf(long guildId) {
        try {
            Long v = db.read(conn -> treasuryOf(conn, guildId));
            return v == null ? 0L : v;
        } catch (SQLException e) {
            return 0L;
        }
    }

    private long treasuryOf(Connection conn, long guildId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT treasury_cents FROM guilds WHERE id=?")) {
            ps.setLong(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    // ------------------------------------------------------------------
    // 预警（§3.7：余额 < 预警线 → 公告每日 1 次 + 在线会长/干部强提醒 + 登录提醒）
    // ------------------------------------------------------------------

    /** 资金池变动后检查：低于预警线则走预警流程（每日公告一次）。 */
    public void checkWarningAfterChange(long guildId) {
        record Info(String name, long treasury, String lastWarnDate) {
        }
        Info info;
        try {
            info = db.read(conn -> {
                Guild g = guildById(conn, guildId);
                if (g == null) {
                    return null;
                }
                return new Info(g.name(), treasuryOf(conn, guildId), warnDateOf(conn, guildId));
            });
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "预警读检查失败: guild=" + guildId, e);
            return;
        }
        if (info == null || info.treasury() >= config.treasuryWarningCents()) {
            return;
        }
        String today = LocalDate.now(config.timezone()).toString();
        if (today.equals(info.lastWarnDate())) {
            return; // 今日已公告
        }
        // 写：标记今日已公告 + 审计
        try {
            db.submitSync("treasury-warn-mark", c -> {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE guilds SET treasury_warn_date=? WHERE id=?")) {
                    ps.setString(1, today);
                    ps.setLong(2, guildId);
                    ps.executeUpdate();
                }
                AuditLogger.log(c, "SERVER", AuditLogger.TREASURY_WARNING, info.treasury(), info.name(),
                        "treasury=" + Money.format(info.treasury())
                                + " < warning=" + Money.format(config.treasuryWarningCents()));
                return null;
            });
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "预警标记失败: guild=" + guildId, e);
            return;
        }
        broadcastWarning(guildId, info.name(), info.treasury());
    }

    /** 每日 0 点任务入口：全部公会预警巡检（公告每日一次）。 */
    public void dailyWarningSweep() {
        for (Guild g : guildService.listGuilds()) {
            checkWarningAfterChange(g.id());
        }
    }

    /** 玩家登录提醒：属于公会且资金池低于预警线且身份为会长/干部时发送（§3.7 离线者登录时提醒）。 */
    public void onLoginReminder(UUID uuid) {
        GuildService.Membership ms = guildService.membershipOf(uuid);
        if (ms == null || !ms.role().isAtLeastOfficer()) {
            return;
        }
        long treasury = treasuryOf(ms.guild().id());
        if (treasury < config.treasuryWarningCents()) {
            Player p = Bukkit.getPlayer(uuid);
            if (p != null) {
                p.sendMessage("§e[MCAgora] §c公会「" + ms.guild().name() + "」资金池余额 "
                        + Money.format(treasury) + " 金币，已低于预警线 "
                        + Money.format(config.treasuryWarningCents()) + "（3 天领地租金）。"
                        + "请组织成员存入（/guild deposit <金额|all>），以免影响后续续租。");
            }
        }
    }

    /** 公会频道公告 + 在线会长/干部强提醒。 */
    private void broadcastWarning(long guildId, String guildName, long treasury) {
        List<Guild.Member> members = guildService.membersOf(guildId);
        String guildMsg = "§e[公会] §c资金池余额 §f" + Money.format(treasury) + "§c，低于预警线 §f"
                + Money.format(config.treasuryWarningCents()) + "§c（3 天领地租金）。"
                + "全员可用 /guild deposit 存入/捐献，保障公会的家！";
        for (Guild.Member m : members) {
            Player p = Bukkit.getPlayer(m.uuid());
            if (p != null && p.isOnline()) {
                if (m.role().isAtLeastOfficer()) {
                    // 会长/干部：强提醒（红字）
                    p.sendMessage("§4[MCAgora 资金预警] §c公会「" + guildName + "」资金池仅剩 "
                            + Money.format(treasury) + " 金币（< 预警线 "
                            + Money.format(config.treasuryWarningCents()) + "）！");
                }
                p.sendMessage(guildMsg);
            }
        }
    }

    private String warnDateOf(Connection conn, long guildId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT treasury_warn_date FROM guilds WHERE id=?")) {
            ps.setLong(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private Guild guildById(Connection conn, long guildId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM guilds WHERE id=?")) {
            ps.setLong(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Guild(rs.getLong("id"), rs.getString("name"), rs.getString("tag"),
                        UUID.fromString(rs.getString("leader_uuid")), rs.getString("leader_name"),
                        rs.getLong("treasury_cents"), rs.getInt("officer_rate_milli"),
                        rs.getInt("member_rate_milli"), rs.getInt("auto_renew") == 1,
                        rs.getLong("created_at")) : null;
            }
        }
    }
}
