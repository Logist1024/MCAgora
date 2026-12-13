package com.mcagora.audit;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/**
 * 审计日志（§11.7）：表 audit_log(id, time, actor, action, amount, target, detail)。
 *
 * <p><b>设计要点</b>：审计行必须在<b>业务同一事务</b>内写入（入队同一个 Transaction 体），
 * 保证「账变了必有痕、痕在账必在」——审计与业务共生成败。
 * 保留 ≥90 天（清理由每日任务/后续 Phase 接入）。</p>
 */
public final class AuditLogger {

    // ---- action 常量（P1 覆盖：兑换/资金池/公会治理/管理员操作）----
    public static final String EXCHANGE_DEPOSIT = "exchange_deposit";       // 金币物品→余额
    public static final String EXCHANGE_WITHDRAW = "exchange_withdraw";     // 余额→金币物品
    public static final String EXCHANGE_WITHDRAW_COMPENSATE = "exchange_withdraw_compensate"; // 提现补偿回补
    public static final String TREASURY_DEPOSIT = "treasury_deposit";       // 资金池存入/捐献
    public static final String TREASURY_REFUND = "treasury_refund";         // 解散时资金池退还会长
    public static final String TREASURY_WARNING = "treasury_warning";       // 资金池预警触发
    public static final String GUILD_CREATE = "guild_create";               // 管理员创建公会
    public static final String GUILD_DISSOLVE = "guild_dissolve";           // 解散（自解散/强制）
    public static final String GUILD_TRANSFER = "guild_transfer";           // 转让会长（自转/强制）
    public static final String GUILD_INVITE = "guild_invite";               // 发出邀请
    public static final String GUILD_JOIN = "guild_join";                   // 接受邀请入会
    public static final String GUILD_LEAVE = "guild_leave";                 // 主动退会
    public static final String GUILD_KICK = "guild_kick";                   // 踢人（附冷却）
    public static final String GUILD_PROMOTE = "guild_promote";             // 升职
    public static final String GUILD_DEMOTE = "guild_demote";               // 降职
    public static final String GUILD_RATE_SET = "guild_rate_set";           // 会长设置抽成费率
    public static final String ADMIN_RELOAD = "admin_reload";               // 管理员重载配置
    public static final String ADMIN_BACKUP = "admin_backup";               // 管理员触发备份

    private AuditLogger() {
    }

    /**
     * 在事务连接上写审计行（与业务同事务）。
     *
     * @param conn   串行队列事务连接
     * @param actor  操作者（玩家名 / "SERVER" / "ADMIN"）
     * @param action 动作常量
     * @param amountCents 金额（分），可空（非资金类操作）
     * @param target 对象（公会名/玩家名等）
     * @param detail 明细（JSON 或自由文本，可空）
     */
    public static void log(Connection conn, String actor, String action,
                           Long amountCents, String target, String detail) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO audit_log(time, actor, action, amount, target, detail) VALUES (?,?,?,?,?,?)")) {
            ps.setLong(1, Instant.now().toEpochMilli());
            ps.setString(2, actor == null ? "unknown" : actor);
            ps.setString(3, action);
            if (amountCents == null) {
                ps.setNull(4, java.sql.Types.INTEGER);
            } else {
                ps.setLong(4, amountCents);
            }
            ps.setString(5, target);
            ps.setString(6, detail);
            ps.executeUpdate();
        }
    }

    /** 便捷：金额文本化（供 detail 拼接）。 */
    public static String centsText(long cents) {
        return com.mcagora.economy.Money.format(cents);
    }

    /** 便捷：时间文本（UTC+偏移由调用方决定，这里用 ISO）。 */
    public static String timeText(long epochMilli) {
        return Timestamp.from(Instant.ofEpochMilli(epochMilli)).toString();
    }
}
