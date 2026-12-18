package dev.mcagora.guild;

import java.math.BigDecimal;

/** 公会玩法参数（config.yml → 运行期规则；reload 后以新值生效）。 */
public record GuildRules(
        int nameMin,
        int nameMax,
        int tagMin,
        int tagMax,
        int maxMembers,
        int officerLimit,
        long inviteExpireMillis,
        boolean kickCooldownEnabled,
        long kickCooldownMillis,
        long leaderOfflineDays,
        long leaderOfflineWarnDays,
        BigDecimal defaultOfficerFee,
        BigDecimal defaultMemberFee) {
}
