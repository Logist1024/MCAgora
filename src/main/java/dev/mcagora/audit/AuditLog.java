package dev.mcagora.audit;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * §11.7 审计日志：所有资金/权限/管理员敏感操作在与其业务变更
 * 同一条 SQLite 事务内写入（保证"改了账必有痕、有痕必与账同生共死"）。
 */
public final class AuditLog {

    // Phase 1 动作清单
    public static final String BALANCE_DEPOSIT = "BALANCE_DEPOSIT";
    public static final String BALANCE_WITHDRAW = "BALANCE_WITHDRAW";
    public static final String FUND_DONATE = "FUND_DONATE";
    public static final String GUILD_CREATE = "GUILD_CREATE";
    public static final String GUILD_DISSOLVE = "GUILD_DISSOLVE";
    public static final String GUILD_DISSOLVE_REFUND = "GUILD_DISSOLVE_REFUND";
    public static final String GUILD_TRANSFER = "GUILD_TRANSFER";
    public static final String LEADER_AUTOTRANSFER = "LEADER_AUTOTRANSFER";
    public static final String GUILD_PROMOTE = "GUILD_PROMOTE";
    public static final String GUILD_DEMOTE = "GUILD_DEMOTE";
    public static final String GUILD_INVITE = "GUILD_INVITE";
    public static final String GUILD_INVITE_ACCEPT = "GUILD_INVITE_ACCEPT";
    public static final String GUILD_INVITE_DECLINE = "GUILD_INVITE_DECLINE";
    public static final String GUILD_KICK = "GUILD_KICK";
    public static final String GUILD_LEAVE = "GUILD_LEAVE";
    public static final String GUILD_FEE_SET = "GUILD_FEE_SET";
    public static final String GADMIN_CREATE = "GADMIN_CREATE";
    public static final String GADMIN_DISSOLVE = "GADMIN_DISSOLVE";
    public static final String GADMIN_TRANSFER = "GADMIN_TRANSFER";
    public static final String GADMIN_RELOAD = "GADMIN_RELOAD";
    // Phase 2 动作清单（§5/§11.7）
    public static final String LAND_RENT = "LAND_RENT";
    public static final String LAND_RENEW_MANUAL = "LAND_RENEW_MANUAL";
    public static final String LAND_RENEW_AUTO = "LAND_RENEW_AUTO";
    public static final String LAND_RENEW_AUTO_FAIL = "LAND_RENEW_AUTO_FAIL";
    public static final String LAND_GRACE_ENTER = "LAND_GRACE_ENTER";
    public static final String LAND_AUTO_SET = "LAND_AUTO_SET";
    public static final String LAND_RELEASE = "LAND_RELEASE";
    public static final String LAND_RELEASE_DONE = "LAND_RELEASE_DONE";
    public static final String LAND_UNRENT = "LAND_UNRENT";
    public static final String GADMIN_LAND_RELEASE = "GADMIN_LAND_RELEASE";
    // Phase 3 动作清单（§4/§11.7）
    public static final String SHOP_BUY = "SHOP_BUY";
    public static final String SHOP_SELL = "SHOP_SELL";
    public static final String MARKET_LIST = "MARKET_LIST";
    public static final String MARKET_CANCEL = "MARKET_CANCEL";
    public static final String MARKET_BUY = "MARKET_BUY";
    public static final String MARKET_SOLD = "MARKET_SOLD";
    public static final String MARKET_EXPIRE = "MARKET_EXPIRE";
    public static final String BASE_TAX = "BASE_TAX";
    public static final String FUND_FEE_IN = "FUND_FEE_IN";
    public static final String DELIVER_PENDING = "DELIVER_PENDING";
    public static final String MAIL_IN = "MAIL_IN";
    public static final String MAIL_CLAIM = "MAIL_CLAIM";
    public static final String ESCROW_HOLD = "ESCROW_HOLD";
    public static final String ESCROW_RELEASE = "ESCROW_RELEASE";
    public static final String TASK_REWARD = "TASK_REWARD";
    public static final String TASK_BONUS = "TASK_BONUS";
    public static final String CHECKIN = "CHECKIN";
    public static final String ONLINE_REWARD = "ONLINE_REWARD";
    // Phase 4 动作清单（§6/§7/§11.7）
    public static final String SPECIAL_BUY = "SPECIAL_BUY";
    public static final String SPECIAL_GIVE = "SPECIAL_GIVE";
    public static final String SPECIAL_USE = "SPECIAL_USE";
    public static final String WEB_LOGIN = "WEB_LOGIN";
    public static final String WEB_LOGIN_FAIL = "WEB_LOGIN_FAIL";
    public static final String WEB_LOGOUT = "WEB_LOGOUT";
    public static final String WEB_TOKEN_CREATE = "WEB_TOKEN_CREATE";
    public static final String WEB_TOKEN_RESET = "WEB_TOKEN_RESET";
    public static final String WEB_EXEC = "WEB_EXEC";
    public static final String GADMIN_ITEM_GIVE = "GADMIN_ITEM_GIVE";

    private AuditLog() {}

    public static void write(Connection c, long now, String actor, String action,
                             Long amountCents, String target, String detail) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO audit_log(time, actor, action, amount_cents, target, detail) "
                        + "VALUES(?,?,?,?,?,?)")) {
            ps.setLong(1, now);
            ps.setString(2, actor);
            ps.setString(3, action);
            if (amountCents == null) ps.setNull(4, java.sql.Types.INTEGER);
            else ps.setLong(4, amountCents);
            ps.setString(5, target);
            ps.setString(6, detail);
            ps.executeUpdate();
        }
    }
}
