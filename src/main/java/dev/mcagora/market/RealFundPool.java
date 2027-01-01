package dev.mcagora.market;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.economy.FundPoolApi;
import dev.mcagora.guild.Role;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * FundPoolApi 真实实现（Phase 3，§3.8/§4.3，替换 P1 Noop）：
 * 按卖家身份收取抽成——从卖家成交所得中扣除、计入卖家公会资金池并审计；
 * 卖家无公会返回 0；会长免收、干部/成员按各自费率（库内 guilds 表为准）。
 * 契约：在调用方的写队列事务内执行（§11.3）。
 */
public final class RealFundPool implements FundPoolApi {

    @Override
    public long chargeSellerFee(Connection c, String sellerUuid, long grossCents, long now)
            throws SQLException {
        int permille = sellerFeePermille(c, sellerUuid);
        if (permille <= 0) return 0L;
        long fee = Money.feeCents(grossCents, permille);
        if (fee <= 0) return 0L;
        int guildId = guildIdOfMember(c, sellerUuid);
        if (guildId < 0) return 0L;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE guilds SET fund_cents = fund_cents + ? WHERE id=? AND dissolved=0 AND fund_cents<=?")) {
            ps.setLong(1, fee);
            ps.setInt(2, guildId);
            ps.setLong(3, Long.MAX_VALUE - fee);
            if (ps.executeUpdate() != 1) throw new SQLException("公会资金入账失败或余额超限");
        }
        AuditLog.write(c, now, "server", AuditLog.FUND_FEE_IN, fee, "guild:" + guildId,
                "seller=" + sellerUuid + " gross=" + grossCents + " permille=" + permille);
        return fee;
    }

    /** 卖家费率（permille）：会长 0、干部 officer_fee_permille、成员 member_fee_permille；无公会 0。 */
    public static int sellerFeePermille(Connection c, String sellerUuid) throws SQLException {
        int guildId = guildIdOfMember(c, sellerUuid);
        if (guildId < 0) return 0;
        String role = roleOf(c, guildId, sellerUuid);
        if (role == null || Role.of(role) == Role.LEADER) return 0;
        boolean officer = Role.of(role) == Role.OFFICER;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + (officer ? "officer_fee_permille" : "member_fee_permille")
                        + " FROM guilds WHERE id=? AND dissolved=0")) {
            ps.setInt(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** 卖家所在公会 id（无公会/已解散返回 -1）。 */
    public static int guildIdOfMember(Connection c, String sellerUuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT guild_id FROM guild_members m JOIN guilds g ON g.id=m.guild_id "
                        + "WHERE m.uuid=? AND g.dissolved=0")) {
            ps.setString(1, sellerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        }
    }

    private static String roleOf(Connection c, int guildId, String uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM guild_members WHERE guild_id=? AND uuid=?")) {
            ps.setInt(1, guildId);
            ps.setString(2, uuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }
}
