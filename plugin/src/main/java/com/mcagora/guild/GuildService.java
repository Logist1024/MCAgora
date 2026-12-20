package com.mcagora.guild;

import com.mcagora.audit.AuditLogger;
import com.mcagora.core.ConfigManager;
import com.mcagora.economy.BalanceService;
import com.mcagora.storage.Database;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 公会全套逻辑（§3：创建/邀请/职位/踢人冷却/聊天/转让/解散/费率）。
 *
 * <p><b>规则来源</b>：§3.3 玩法规则、§3.4 三级职位权限、§8.1 数值（全部走 {@link ConfigManager}）。</p>
 *
 * <p><b>事务纪律</b>：所有资金/成员写操作一律 {@code submitSync}（入串行队列 + 单事务包裹，
 * 审计同事务写入）；校验失败抛 {@link GuildRuleException}（消息面向玩家），
 * SQL 异常统一回滚并提示系统繁忙。</p>
 *
 * <p><b>转让后旧会长的职位</b>（文档未细化）：设为干部；若干部已满则要求先降职（不静默降级）。</p>
 */
public final class GuildService {

    /** 面向玩家的规则错误（参数校验/权限/状态不满足）。 */
    public static final class GuildRuleException extends RuntimeException {
        public GuildRuleException(String message) {
            super(message);
        }
    }

    /** 玩家的公会上下文（无公会为 null 值组合）。 */
    public record Membership(Guild guild, GuildRole role) {
    }

    private final JavaPlugin plugin;
    private final Database db;
    private final ConfigManager config;
    private final BalanceService balance;

    /** 二次确认暂存：uuid → (动作, 目标, 过期时间)。 */
    private final ConcurrentHashMap<UUID, PendingAction> pending = new ConcurrentHashMap<>();

    private record PendingAction(String action, String target, long expiresAt) {
        boolean valid() {
            return System.currentTimeMillis() < expiresAt;
        }
    }

    public GuildService(JavaPlugin plugin, Database db, ConfigManager config, BalanceService balance) {
        this.plugin = plugin;
        this.db = db;
        this.config = config;
        this.balance = balance;
    }

    private static final long CONFIRM_WINDOW_MS = 30_000L;

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /** 按公会名查（不区分大小写）。 */
    public Guild guildByName(String name) {
        try {
            return db.read(conn -> queryGuild(conn, "name", name));
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "查询公会失败: " + name, e);
            return null;
        }
    }

    /** 我的公会与职位（无公会返回 null）。 */
    public Membership membershipOf(UUID uuid) {
        try {
            return db.read(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT g.*, m.role AS my_role FROM guild_members m
                        JOIN guilds g ON g.id = m.guild_id WHERE m.uuid=?
                        """)) {
                    ps.setString(1, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            Guild g = mapGuild(rs);
                            return new Membership(g, GuildRole.of(rs.getInt("my_role")));
                        }
                        return null;
                    }
                }
            });
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "查询成员身份失败: " + uuid, e);
            return null;
        }
    }

    /** 公会成员列表（名字 JOIN player_accounts）。 */
    public List<Guild.Member> membersOf(long guildId) {
        try {
            return db.read(conn -> queryMembers(conn, guildId));
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "查询成员失败: guild=" + guildId, e);
            return List.of();
        }
    }

    /** 全部公会（/gadmin list）。 */
    public List<Guild> listGuilds() {
        try {
            return db.read(conn -> {
                List<Guild> out = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT * FROM guilds ORDER BY created_at"); ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapGuild(rs));
                    }
                }
                return out;
            });
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "查询公会列表失败", e);
            return List.of();
        }
    }

    // ------------------------------------------------------------------
    // 创建（§3.2：仅管理员，纯人工）
    // ------------------------------------------------------------------

    /**
     * 管理员创建公会并指定会长（/gadmin create）。
     * 校验：名 2~12 字符；标签 2~5 英文数字；两者全服唯一（不区分大小写）；会长不得已有公会。
     */
    public Guild adminCreate(String actor, String name, String tag, UUID leaderUuid, String leaderName) {
        validateName(name);
        validateTag(tag);
        try {
            return db.submitSync("guild-create", conn -> {
                if (queryGuild(conn, "name", name) != null) {
                    throw new SQLException("RULE:公会名已被使用");
                }
                if (queryGuild(conn, "tag", tag) != null) {
                    throw new SQLException("RULE:标签已被使用");
                }
                if (memberRow(conn, leaderUuid) != null) {
                    throw new SQLException("RULE:" + leaderName + " 已有公会，不能担任会长");
                }
                long now = System.currentTimeMillis();
                long guildId;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO guilds(name, tag, leader_uuid, leader_name, treasury_cents,
                            officer_rate_milli, member_rate_milli, auto_renew, dissolved, created_at)
                        VALUES (?,?,?,?,0,?,?,?,0,?)
                        """)) {
                    ps.setString(1, name);
                    ps.setString(2, tag);
                    ps.setString(3, leaderUuid.toString());
                    ps.setString(4, leaderName);
                    ps.setInt(5, config.commissionOfficerMilli());
                    ps.setInt(6, config.commissionMemberMilli());
                    ps.setInt(7, config.autoRenewDefault() ? 1 : 0);
                    ps.setLong(8, now);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("SELECT last_insert_rowid()");
                     ResultSet rs = ps.executeQuery()) {
                    guildId = rs.next() ? rs.getLong(1) : -1;
                }
                insertMember(conn, guildId, leaderUuid, GuildRole.LEADER, now);
                AuditLogger.log(conn, actor, AuditLogger.GUILD_CREATE, null, name,
                        "tag=" + tag + " leader=" + leaderName);
                Guild g = queryGuildById(conn, guildId);
                if (g == null) {
                    throw new SQLException("创建后读取失败");
                }
                return g;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "创建公会");
        }
    }

    // ------------------------------------------------------------------
    // 邀请（§3.3：邀请制，会长/干部发出，被邀请人同意后加入）
    // ------------------------------------------------------------------

    /** 发出邀请（5 分钟有效期）。 */
    public void invite(UUID inviterUuid, String inviterName, UUID inviteeUuid, String inviteeName) {
        Membership ms = requireMembership(inviterUuid);
        if (!ms.role().isAtLeastOfficer()) {
            throw new GuildRuleException("只有会长或干部可以邀请新人");
        }
        try {
            db.submitSync("guild-invite", conn -> {
                if (memberRow(conn, inviteeUuid) != null) {
                    throw new SQLException("RULE:" + inviteeName + " 已有公会（需先退出原公会）");
                }
                if (kickCooldownActive(conn, inviteeUuid)) {
                    throw new SQLException("RULE:" + inviteeName + " 处于被踢冷却期（24 小时全服范围），暂不可邀请");
                }
                // 重复邀请：删除旧邀请重新计时
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM guild_invites WHERE invitee_uuid=? AND guild_id=?")) {
                    ps.setString(1, inviteeUuid.toString());
                    ps.setLong(2, ms.guild().id());
                    ps.executeUpdate();
                }
                long now = System.currentTimeMillis();
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO guild_invites(guild_id, inviter_uuid, invitee_uuid, guild_name, created_at, expires_at)
                        VALUES (?,?,?,?,?,?)
                        """)) {
                    ps.setLong(1, ms.guild().id());
                    ps.setString(2, inviterUuid.toString());
                    ps.setString(3, inviteeUuid.toString());
                    ps.setString(4, ms.guild().name());
                    ps.setLong(5, now);
                    ps.setLong(6, now + config.inviteExpireSeconds() * 1000L);
                    ps.executeUpdate();
                }
                AuditLogger.log(conn, inviterName, AuditLogger.GUILD_INVITE, null,
                        ms.guild().name(), "invitee=" + inviteeName);
                return null;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "发出邀请");
        }
    }

    /** 我当前有效邀请列表（按时间倒序）。 */
    public List<String> myInvites(UUID inviteeUuid) {
        try {
            return db.read(conn -> {
                List<String> out = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT guild_name, expires_at FROM guild_invites
                        WHERE invitee_uuid=? AND expires_at>? ORDER BY created_at DESC
                        """)) {
                    ps.setString(1, inviteeUuid.toString());
                    ps.setLong(2, System.currentTimeMillis());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.add(rs.getString(1));
                        }
                    }
                }
                return out;
            });
        } catch (SQLException e) {
            return List.of();
        }
    }

    /** 接受邀请入会（可选指定公会名；不指定则要求恰有一条有效邀请）。 */
    public Guild accept(UUID inviteeUuid, String inviteeName, String guildNameOrNull) {
        try {
            return db.submitSync("guild-join", conn -> {
                if (memberRow(conn, inviteeUuid) != null) {
                    throw new SQLException("RULE:你已有公会，需先退出");
                }
                if (kickCooldownActive(conn, inviteeUuid)) {
                    throw new SQLException("RULE:你处于被踢冷却期，暂不可加入公会");
                }
                List<long[]> ids = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT guild_id, guild_name FROM guild_invites
                        WHERE invitee_uuid=? AND expires_at>? ORDER BY created_at DESC
                        """)) {
                    ps.setString(1, inviteeUuid.toString());
                    ps.setLong(2, System.currentTimeMillis());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            ids.add(new long[]{rs.getLong(1)});
                            names.add(rs.getString(2));
                        }
                    }
                }
                if (ids.isEmpty()) {
                    throw new SQLException("RULE:没有有效邀请（邀请 5 分钟过期）");
                }
                int pick = 0;
                if (guildNameOrNull != null) {
                    pick = names.indexOf(guildNameOrNull);
                    if (pick < 0) {
                        throw new SQLException("RULE:没有来自公会「" + guildNameOrNull + "」的有效邀请");
                    }
                } else if (ids.size() > 1) {
                    throw new SQLException("RULE:你有多条邀请，请用 /guild accept <公会名> 指定");
                }
                long guildId = ids.get(pick)[0];
                Guild g = queryGuildById(conn, guildId);
                if (g == null) {
                    throw new SQLException("RULE:公会已不存在");
                }
                int count = memberCount(conn, guildId);
                if (count >= config.maxMembers()) {
                    throw new SQLException("RULE:公会「" + g.name() + "」人数已满（" + config.maxMembers() + "）");
                }
                insertMember(conn, guildId, inviteeUuid, GuildRole.MEMBER, System.currentTimeMillis());
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM guild_invites WHERE invitee_uuid=?")) {
                    ps.setString(1, inviteeUuid.toString());
                    ps.executeUpdate();
                }
                AuditLogger.log(conn, inviteeName, AuditLogger.GUILD_JOIN, null, g.name(), null);
                return g;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "加入公会");
        }
    }

    // ------------------------------------------------------------------
    // 退会 / 踢人 / 职位（§3.3、§3.4、§8.1）
    // ------------------------------------------------------------------

    /** 主动退会（会长不可直接退会，§3.3）。 */
    public void leave(UUID uuid, String name) {
        Membership ms = requireMembership(uuid);
        if (ms.role().isLeader()) {
            throw new GuildRuleException("会长不能直接退会：请先转让会长（/guild leader <玩家>）或解散公会");
        }
        try {
            db.submitSync("guild-leave", conn -> {
                deleteMember(conn, uuid);
                AuditLogger.log(conn, name, AuditLogger.GUILD_LEAVE, null, ms.guild().name(), null);
                return null;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "退出公会");
        }
    }

    /** 踢人（会长可踢干部与成员；干部只能踢普通成员；不可踢会长/自己）。 */
    public void kick(UUID actorUuid, String actorName, UUID targetUuid, String targetName) {
        Membership actor = requireMembership(actorUuid);
        Guild.Member targetRow = memberRowOf(targetUuid);
        if (targetRow == null || targetRow.role() == null) {
            throw new GuildRuleException("目标不在你的公会");
        }
        if (actorUuid.equals(targetUuid)) {
            throw new GuildRuleException("不能踢自己");
        }
        if (targetRow.role().isLeader()) {
            throw new GuildRuleException("不能踢会长");
        }
        if (actor.role() == GuildRole.OFFICER && targetRow.role() != GuildRole.MEMBER) {
            throw new GuildRuleException("干部只能踢出普通成员");
        }
        try {
            db.submitSync("guild-kick", conn -> {
                Guild.Member fresh = memberRowOfIn(conn, targetUuid);
                if (fresh == null || fresh.role() == null || fresh.role().isLeader()) {
                    throw new SQLException("RULE:目标状态已变化，请刷新后重试");
                }
                deleteMember(conn, targetUuid);
                if (config.kickCooldownEnabled()) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO kick_cooldowns(uuid, until) VALUES (?,?)
                            ON CONFLICT(uuid) DO UPDATE SET until=excluded.until
                            """)) {
                        ps.setString(1, targetUuid.toString());
                        ps.setLong(2, System.currentTimeMillis()
                                + config.kickCooldownHours() * 3600_000L);
                        ps.executeUpdate();
                    }
                }
                AuditLogger.log(conn, actorName, AuditLogger.GUILD_KICK, null, actor.guild().name(),
                        "kicked=" + targetName + " cooldown=" + config.kickCooldownHours() + "h");
                return null;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "踢出成员");
        }
    }

    /** 升职（member → officer，会长专用，受干部上限约束）。 */
    public void promote(UUID actorUuid, String actorName, UUID targetUuid, String targetName) {
        changeRole(actorUuid, actorName, targetUuid, targetName, true);
    }

    /** 降职（officer → member，会长专用）。 */
    public void demote(UUID actorUuid, String actorName, UUID targetUuid, String targetName) {
        changeRole(actorUuid, actorName, targetUuid, targetName, false);
    }

    private void changeRole(UUID actorUuid, String actorName, UUID targetUuid, String targetName, boolean up) {
        Membership actor = requireMembership(actorUuid);
        if (!actor.role().isLeader()) {
            throw new GuildRuleException("升降职为会长专属权限");
        }
        if (actorUuid.equals(targetUuid)) {
            throw new GuildRuleException("不能对自己升降职");
        }
        try {
            db.submitSync("guild-role-change", conn -> {
                Guild.Member fresh = memberRowOfIn(conn, targetUuid);
                if (fresh == null || fresh.role() == null) {
                    throw new SQLException("RULE:目标不在你的公会");
                }
                if (fresh.role().isLeader()) {
                    throw new SQLException("RULE:不能对会长升降职");
                }
                if (up) {
                    if (fresh.role() == GuildRole.OFFICER) {
                        throw new SQLException("RULE:" + targetName + " 已是干部");
                    }
                    int officers = countRole(conn, actor.guild().id(), GuildRole.OFFICER);
                    if (officers >= config.maxOfficers()) {
                        throw new SQLException("RULE:干部人数已达上限（" + config.maxOfficers() + "）");
                    }
                    setRole(conn, targetUuid, GuildRole.OFFICER);
                    AuditLogger.log(conn, actorName, AuditLogger.GUILD_PROMOTE, null,
                            actor.guild().name(), "promoted=" + targetName);
                } else {
                    if (fresh.role() == GuildRole.MEMBER) {
                        throw new SQLException("RULE:" + targetName + " 已是普通成员");
                    }
                    setRole(conn, targetUuid, GuildRole.MEMBER);
                    AuditLogger.log(conn, actorName, AuditLogger.GUILD_DEMOTE, null,
                            actor.guild().name(), "demoted=" + targetName);
                }
                return null;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, up ? "升职" : "降职");
        }
    }

    // ------------------------------------------------------------------
    // 转让会长（自转 + 管理员强制，§3.3/§3.10）
    // ------------------------------------------------------------------

    /** 发起转让（二次确认窗口 30 秒）。 */
    public void requestTransfer(UUID leaderUuid, String leaderName, UUID targetUuid, String targetName) {
        Membership ms = requireMembership(leaderUuid);
        if (!ms.role().isLeader()) {
            throw new GuildRuleException("只有会长可以转让会长");
        }
        Guild.Member target = memberRowOf(targetUuid);
        if (target == null || target.role() == null) {
            throw new GuildRuleException("目标不在你的公会");
        }
        if (leaderUuid.equals(targetUuid)) {
            throw new GuildRuleException("不能转让给自己");
        }
        // 干部位预检（转让后旧会长成为干部）
        List<Guild.Member> members = membersOf(ms.guild().id());
        long officers = members.stream().filter(m -> m.role() == GuildRole.OFFICER).count();
        if (officers >= config.maxOfficers() && target.role() == GuildRole.MEMBER) {
            throw new GuildRuleException("转让后你将占用干部位，但干部已满（" + config.maxOfficers()
                    + "）：请先降职一名干部");
        }
        pending.put(leaderUuid, new PendingAction("transfer", targetUuid + "|" + targetName,
                System.currentTimeMillis() + CONFIRM_WINDOW_MS));
    }

    /** 确认转让。 */
    public void confirmTransfer(UUID leaderUuid, String leaderName) {
        PendingAction pa = pending.remove(leaderUuid);
        if (pa == null || !pa.valid() || !"transfer".equals(pa.action())) {
            throw new GuildRuleException("没有待确认的转让（或已超时，请重新发起）");
        }
        String[] parts = pa.target().split("\\|", 2);
        UUID targetUuid = UUID.fromString(parts[0]);
        String targetName = parts[1];
        doTransfer("self:" + leaderName, leaderUuid, leaderName, targetUuid, targetName);
    }

    /** 管理员强制转让（§3.10）。 */
    public void adminTransfer(String actor, String guildName, UUID targetUuid, String targetName) {
        Guild g = requireGuild(guildName);
        doTransfer(actor, g.leaderUuid(), g.leaderName(), targetUuid, targetName);
    }

    private void doTransfer(String actor, UUID oldLeaderUuid, String oldLeaderName,
                            UUID targetUuid, String targetName) {
        try {
            db.submitSync("guild-transfer", conn -> {
                Guild gRow = queryGuild(conn, "name", currentGuildName(conn, oldLeaderUuid));
                if (gRow == null) {
                    throw new SQLException("RULE:公会已不存在");
                }
                Guild.Member target = memberRowOfIn(conn, targetUuid);
                if (target == null || target.role() == null) {
                    throw new SQLException("RULE:" + targetName + " 不在该公会");
                }
                if (target.role().isLeader()) {
                    throw new SQLException("RULE:目标已是会长");
                }
                long officers = countRoleInTx(conn, gRow.id(), GuildRole.OFFICER);
                if (target.role() == GuildRole.MEMBER && officers >= config.maxOfficers()) {
                    throw new SQLException("RULE:干部位已满，无法完成转让");
                }
                // 新会长
                setRole(conn, targetUuid, GuildRole.LEADER);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE guilds SET leader_uuid=?, leader_name=? WHERE id=?")) {
                    ps.setString(1, targetUuid.toString());
                    ps.setString(2, targetName);
                    ps.setLong(3, gRow.id());
                    ps.executeUpdate();
                }
                // 旧会长 → 干部（文档未细化，语义：保留管理权；干部满时已在入口拦截）
                setRole(conn, oldLeaderUuid, GuildRole.OFFICER);
                AuditLogger.log(conn, actor, AuditLogger.GUILD_TRANSFER, null, gRow.name(),
                        "from=" + oldLeaderName + " to=" + targetName);
                return null;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "转让会长");
        }
    }

    // ------------------------------------------------------------------
    // 解散（会长二次确认 + 管理员强制，§3.7 资金池退还会长）
    // ------------------------------------------------------------------

    /** 发起解散（二次确认窗口 30 秒）。 */
    public void requestDisband(UUID leaderUuid) {
        Membership ms = requireMembership(leaderUuid);
        if (!ms.role().isLeader()) {
            throw new GuildRuleException("只有会长可以解散公会");
        }
        pending.put(leaderUuid, new PendingAction("disband", ms.guild().name(),
                System.currentTimeMillis() + CONFIRM_WINDOW_MS));
    }

    /** 确认解散。 */
    public void confirmDisband(UUID leaderUuid, String leaderName) {
        PendingAction pa = pending.remove(leaderUuid);
        if (pa == null || !pa.valid() || !"disband".equals(pa.action())) {
            throw new GuildRuleException("没有待确认的解散（或已超时，请重新发起）");
        }
        doDisband("self:" + leaderName, pa.target(), leaderUuid, leaderName);
    }

    /** 管理员强制解散（§3.10；资金池按 §3.7 退还解散时刻的现任会长）。 */
    public void adminDissolve(String actor, String guildName) {
        Guild g = requireGuild(guildName);
        doDisband(actor, guildName, g.leaderUuid(), g.leaderName());
    }

    private void doDisband(String actor, String guildName, UUID leaderUuid, String leaderName) {
        try {
            db.submitSync("guild-dissolve", conn -> {
                Guild g = queryGuild(conn, "name", guildName);
                if (g == null) {
                    throw new SQLException("RULE:公会「" + guildName + "」不存在");
                }
                // 校验发起者仍是现任会长（防止请求后已转让）
                Guild.Member currentLeader = memberRowOfIn(conn, leaderUuid);
                if (currentLeader == null || currentLeader.role() != GuildRole.LEADER) {
                    throw new SQLException("RULE:你已不是该公会现任会长");
                }
                // 资金池余额退还给解散生效时刻的现任会长（§3.7 唯一提取出口）
                long treasury = g.treasuryCents();
                if (treasury > 0) {
                    balance.adjustBalance(conn, leaderUuid, leaderName, treasury);
                    AuditLogger.log(conn, actor, AuditLogger.TREASURY_REFUND, treasury, g.name(),
                            "refund_to=" + leaderName + " (解散退还)");
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM guild_members WHERE guild_id=?")) {
                    ps.setLong(1, g.id());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM guild_invites WHERE guild_id=?")) {
                    ps.setLong(1, g.id());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM guilds WHERE id=?")) {
                    ps.setLong(1, g.id());
                    ps.executeUpdate();
                }
                AuditLogger.log(conn, actor, AuditLogger.GUILD_DISSOLVE, null, g.name(),
                        "treasury_refunded=" + AuditLogger.centsText(treasury));
                return treasury;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "解散公会");
        }
    }

    // ------------------------------------------------------------------
    // 抽成费率（§3.8：会长可设，0~0.05 步进 0.001）
    // ------------------------------------------------------------------

    /** 设置干部/成员抽成费率（rate 为千分分子）。 */
    public void setRate(UUID actorUuid, String actorName, boolean officer, int rateMilli) {
        Membership ms = requireMembership(actorUuid);
        if (!ms.role().isLeader()) {
            throw new GuildRuleException("设置交易抽成费率为会长专属权限");
        }
        int min = config.commissionMinMilli();
        int max = config.commissionMaxMilli();
        int step = config.commissionStepMilli();
        if (rateMilli < min || rateMilli > max) {
            throw new GuildRuleException("费率须在 " + com.mcagora.economy.Money.describeRate(min)
                    + " ~ " + com.mcagora.economy.Money.describeRate(max) + " 之间");
        }
        if (rateMilli % step != 0) {
            throw new GuildRuleException("费率须按 " + com.mcagora.economy.Money.describeRate(step) + " 步进");
        }
        try {
            db.submitSync("guild-rate-set", conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        officer ? "UPDATE guilds SET officer_rate_milli=? WHERE id=?"
                                : "UPDATE guilds SET member_rate_milli=? WHERE id=?")) {
                    ps.setInt(1, rateMilli);
                    ps.setLong(2, ms.guild().id());
                    ps.executeUpdate();
                }
                AuditLogger.log(conn, actorName, AuditLogger.GUILD_RATE_SET, null, ms.guild().name(),
                        (officer ? "officer" : "member") + " rate=" + rateMilli + "‰");
                return null;
            });
        } catch (SQLException e) {
            throw ruleOrSystem(e, "设置费率");
        }
    }

    // ------------------------------------------------------------------
    // 公共校验
    // ------------------------------------------------------------------

    public Membership requireMembership(UUID uuid) {
        Membership ms = membershipOf(uuid);
        if (ms == null) {
            throw new GuildRuleException("你还没有公会");
        }
        return ms;
    }

    public Guild requireGuild(String name) {
        Guild g = guildByName(name);
        if (g == null) {
            throw new GuildRuleException("公会「" + name + "」不存在");
        }
        return g;
    }

    void validateName(String name) {
        if (name == null) {
            throw new GuildRuleException("公会名不能为空");
        }
        int len = name.codePointCount(0, name.length());
        if (len < config.nameMinLength() || len > config.nameMaxLength()) {
            throw new GuildRuleException("公会名长度须为 " + config.nameMinLength() + "~"
                    + config.nameMaxLength() + " 个字符（允许中文）");
        }
        if (!name.matches("[\\p{L}\\p{N}_]+")) {
            throw new GuildRuleException("公会名只能包含中文/字母/数字/下划线");
        }
    }

    void validateTag(String tag) {
        if (tag == null || !tag.matches("[A-Za-z0-9]{" + config.tagMinLength() + "," + config.tagMaxLength() + "}")) {
            throw new GuildRuleException("标签须为 " + config.tagMinLength() + "~" + config.tagMaxLength()
                    + " 位英文/数字");
        }
    }

    // ------------------------------------------------------------------
    // SQL 辅助（读通道与事务体共用）
    // ------------------------------------------------------------------

    private Guild queryGuild(Connection conn, String column, String value) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM guilds WHERE " + column + "=?")) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapGuild(rs) : null;
            }
        }
    }

    private Guild queryGuildById(Connection conn, long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM guilds WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapGuild(rs) : null;
            }
        }
    }

    private Guild mapGuild(ResultSet rs) throws SQLException {
        return new Guild(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("tag"),
                UUID.fromString(rs.getString("leader_uuid")),
                rs.getString("leader_name"),
                rs.getLong("treasury_cents"),
                rs.getInt("officer_rate_milli"),
                rs.getInt("member_rate_milli"),
                rs.getInt("auto_renew") == 1,
                rs.getLong("created_at"));
    }

    private List<Guild.Member> queryMembers(Connection conn, long guildId) throws SQLException {
        List<Guild.Member> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT m.uuid, m.role, m.joined_at, m.last_seen, COALESCE(a.name, 'unknown') AS name
                FROM guild_members m LEFT JOIN player_accounts a ON a.uuid = m.uuid
                WHERE m.guild_id=? ORDER BY m.role DESC, m.joined_at ASC
                """)) {
            ps.setLong(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Guild.Member(
                            UUID.fromString(rs.getString("uuid")),
                            rs.getString("name"),
                            GuildRole.of(rs.getInt("role")),
                            rs.getLong("joined_at"),
                            rs.getLong("last_seen")));
                }
            }
        }
        return out;
    }

    private Guild.Member memberRowOfIn(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT m.uuid, m.role, m.joined_at, m.last_seen, COALESCE(a.name, 'unknown') AS name,
                       m.guild_id
                FROM guild_members m LEFT JOIN player_accounts a ON a.uuid = m.uuid
                WHERE m.uuid=?
                """)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new Guild.Member(UUID.fromString(rs.getString("uuid")), rs.getString("name"),
                            GuildRole.of(rs.getInt("role")), rs.getLong("joined_at"), rs.getLong("last_seen"));
                }
                return null;
            }
        }
    }

    /** 读通道版成员查询。 */
    Guild.Member memberRowOf(UUID uuid) {
        try {
            return db.read(conn -> memberRowOfIn(conn, uuid));
        } catch (SQLException e) {
            return null;
        }
    }

    private Object[] memberRow(Connection conn, UUID uuid) throws SQLException {
        Guild.Member m = memberRowOfIn(conn, uuid);
        return m == null ? null : new Object[]{m};
    }

    private boolean kickCooldownActive(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM kick_cooldowns WHERE uuid=? AND until>?")) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, System.currentTimeMillis());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private int memberCount(Connection conn, long guildId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM guild_members WHERE guild_id=?")) {
            ps.setLong(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private int countRole(Connection conn, long guildId, GuildRole role) throws SQLException {
        return countRoleInTx(conn, guildId, role);
    }

    private int countRoleInTx(Connection conn, long guildId, GuildRole role) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM guild_members WHERE guild_id=? AND role=?")) {
            ps.setLong(1, guildId);
            ps.setInt(2, role.code());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private void insertMember(Connection conn, long guildId, UUID uuid, GuildRole role, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO guild_members(uuid, guild_id, role, joined_at, last_seen)
                VALUES (?,?,?,?,?)
                """)) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, guildId);
            ps.setInt(3, role.code());
            ps.setLong(4, now);
            ps.setLong(5, now);
            ps.executeUpdate();
        }
    }

    private void setRole(Connection conn, UUID uuid, GuildRole role) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guild_members SET role=? WHERE uuid=?")) {
            ps.setInt(1, role.code());
            ps.setString(2, uuid.toString());
            ps.executeUpdate();
        }
    }

    private void deleteMember(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM guild_members WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
    }

    private String currentGuildName(Connection conn, UUID leaderUuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT name FROM guilds WHERE leader_uuid=? ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, leaderUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** SQL 异常 → 规则消息（RULE: 前缀）或系统繁忙。 */
    private GuildRuleException ruleOrSystem(SQLException e, String op) {
        String msg = e.getMessage();
        if (msg != null && msg.startsWith("RULE:")) {
            return new GuildRuleException(msg.substring(5));
        }
        plugin.getLogger().log(Level.WARNING, op + " 事务失败（已回滚）: " + msg, e);
        return new GuildRuleException(op + "失败：系统繁忙（事务已回滚），请稍后再试");
    }
}
