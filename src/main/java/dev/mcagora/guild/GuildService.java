package dev.mcagora.guild;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.cache.Views.InviteView;
import dev.mcagora.cache.Views.MemberView;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 公会领域服务（§3）：创建/解散/转让/升降职/邀请/踢人/退会/抽成设置/资金池存入。
 *
 * 一致性约定（§11.3）：所有变更 = 单条 SQLite 事务（权威校验+变更+审计），
 * 缓存快照仅在 COMMIT 成功后由队列线程打补丁；展示与预校验读缓存，事务内再验。
 */
public final class GuildService {

    private final Database db;
    private final WriteQueue queue;
    private final DataCache cache;
    private final Supplier<GuildRules> rules;

    public GuildService(Database db, WriteQueue queue, DataCache cache, Supplier<GuildRules> rules) {
        this.db = db;
        this.queue = queue;
        this.cache = cache;
        this.rules = rules;
    }

    // ---------- 结果记录 ----------

    public record DissolveResult(String guildName, UUID leaderUuid, String leaderName, long fundCents) {}
    public record TransferNotice(int guildId, String guildName, UUID oldLeader, String newLeaderName) {}
    public record InviteResult(String guildName, String guildTag, int expireMinutes) {}
    public record AcceptResult(String guildName, int memberCount) {}
    public record DonateResult(long newFundCents, long newBalanceCents) {}
    public record GuildSummary(int id, String name, String tag, UUID leader, String leaderName,
                               int memberCount, long fundCents, int officerFeePermille,
                               int memberFeePermille, long createdAt, List<String> memberNames) {}

    /** 每个队列任务独享补丁：事务内只收集快照，回滚后不复用，提交回调不再访问数据库。 */
    private final class CachePatch implements Runnable {
        private final List<Runnable> changes = new ArrayList<>();

        void guild(GuildSnapshot snapshot) {
            changes.add(() -> cache.putGuild(snapshot));
        }

        void account(AccountView account) {
            changes.add(() -> cache.putAccount(account));
        }

        void invites(UUID player, List<InviteView> invites) {
            changes.add(() -> cache.setInvites(player, invites));
        }

        void cooldown(UUID player, long time) {
            changes.add(() -> cache.putKickCooldown(player, time));
        }

        @Override public void run() {
            changes.forEach(Runnable::run);
        }
    }

    @FunctionalInterface
    private interface GuildJob<T> {
        Result<T> run(Connection conn, CachePatch patch) throws SQLException;
    }

    private <T> CompletableFuture<Result<T>> update(GuildJob<T> job) {
        CachePatch patch = new CachePatch();
        return queue.submitTx(patch, conn -> job.run(conn, patch));
    }

    // ---------- 启动全量加载 ----------

    /** 启动阶段（命令开放前）同步加载全部缓存。 */
    public void loadCacheNow() throws Exception {
        loadCacheNow(System.currentTimeMillis());
    }

    public void loadCacheNow(long now) throws Exception {
        var result = queue.joinNow(conn -> {
            CachePatch patch = new CachePatch();
            patch.changes.add(cache::clear);
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT uuid, name, balance_cents, last_seen FROM players");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    patch.account(new AccountView(Ids.parse(rs.getString(1)), rs.getString(2),
                            rs.getLong(3), rs.getLong(4)));
                }
            }
            List<Integer> guildIds = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM guilds WHERE dissolved=0");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) guildIds.add(rs.getInt(1));
            }
            for (int id : guildIds) {
                GuildSnapshot s = loadSnapshot(conn, id);
                if (s != null) patch.guild(s);
            }
            try (PreparedStatement ps = conn.prepareStatement("SELECT uuid, kicked_at FROM kick_cooldowns");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) patch.cooldown(Ids.parse(rs.getString(1)), rs.getLong(2));
            }
            List<UUID> invitees = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT DISTINCT invitee_uuid FROM guild_invites WHERE status='PENDING' AND expires_at > ?")) {
                ps.setLong(1, now);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) invitees.add(Ids.parse(rs.getString(1)));
                }
            }
            for (UUID u : invitees) patch.invites(u, loadInvites(conn, u, now));
            patch.run();
            return Result.success(null);
        });
        if (!result.ok) throw new IllegalStateException("公会缓存加载失败: " + result.code);
    }

    // ---------- 公会创建（仅管理员，§3.2/§3.10） ----------

    public CompletableFuture<Result<GuildSummary>> create(String actor, String name, String tag,
                                                          UUID leaderUuid, long now) {
        GuildRules r = rules.get();
        int officerFee = feePermille(r.defaultOfficerFee());
        int memberFee = feePermille(r.defaultMemberFee());
        return update((conn, patch) -> {
            if (!Ledger.accountExists(conn, leaderUuid)) return Result.fail("guild.target-unknown");
            if (guildExistsByNameOrTag(conn, name, tag)) return Result.fail("guild.name-taken");
            // 老版本解散的公会没改占位名、还占着唯一键：先让它让位（D-032）
            tombstoneHolders(conn, name, tag);
            String inGuild = guildNameOfMember(conn, leaderUuid);
            if (inGuild != null) return Result.fail("guild.leader-in-guild", inGuild);

            long newId;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO guilds(name, tag, fund_cents, officer_fee_permille, member_fee_permille, "
                            + "leader_uuid, created_at) VALUES(?, ?, 0, ?, ?, ?, ?)")) {
                ps.setString(1, name);
                ps.setString(2, tag);
                ps.setInt(3, officerFee);
                ps.setInt(4, memberFee);
                ps.setString(5, Ids.fmt(leaderUuid));
                ps.setLong(6, now);
                ps.executeUpdate();
                newId = lastInsertRowId(conn);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO guild_members(guild_id, uuid, role, joined_at) VALUES(?,?,'LEADER',?)")) {
                ps.setInt(1, (int) newId);
                ps.setString(2, Ids.fmt(leaderUuid));
                ps.setLong(3, now);
                ps.executeUpdate();
            }
            String leaderName = Ledger.nameOf(conn, leaderUuid);
            AuditLog.write(conn, now, actor, AuditLog.GUILD_CREATE, null,
                    name, "tag=" + tag + " leader=" + leaderName);
            GuildSnapshot snap = loadSnapshot(conn, (int) newId);
            patch.guild(snap);
            return Result.success(new GuildSummary(snap.id(), snap.name(), snap.tag(), leaderUuid,
                    leaderName, 1, 0L, snap.officerFeePermille(), snap.memberFeePermille(),
                    snap.createdAt(), List.of(leaderName)));
        });
    }

    /** 干部/成员默认抽成（permille）来自 config（步进 0.001）。 */
    private int feePermille(java.math.BigDecimal fee) {
        return fee.movePointRight(3).intValue();
    }


    // ---------- 解散（会长二次确认 / 管理员强制，§3.7 退还现任会长） ----------

    public CompletableFuture<Result<DissolveResult>> dissolve(int guildId, String actor,
                                                              boolean byAdmin, long now) {
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (!byAdmin && (!isUuid(actor) || !snap.isLeader(Ids.parse(actor)))) {
                return Result.fail("guild.dissolve-no-perm");
            }

            String leaderName = Ledger.nameOf(conn, snap.leaderUuid());
            long fund = snap.fundCents();
            if (fund > 0) {
                Ledger.addBalance(conn, snap.leaderUuid(), fund);
                AuditLog.write(conn, now, actor, AuditLog.GUILD_DISSOLVE_REFUND, fund,
                        Ids.fmt(snap.leaderUuid()), "guild=" + snap.name());
                patch.account(loadAccount(conn, snap.leaderUuid()));
            }
            // 资金池已全额退还会长，行上一并清零（已解散公会不留账面余额，D-032）
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE guilds SET dissolved=1, fund_cents=0 WHERE id=?")) {
                ps.setInt(1, guildId);
                if (ps.executeUpdate() != 1) throw new SQLException("公会解散未生效");
            }
            // 解散即释放名字/标签（D-032）：这一行改用占位名，原名和标签留给新公会
            renameToTombstone(conn, guildId, snap.name(), snap.tag());
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM guild_members WHERE guild_id=?")) {
                ps.setInt(1, guildId);
                ps.executeUpdate();
            }
            List<UUID> invitees = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT DISTINCT invitee_uuid FROM guild_invites WHERE guild_id=? AND status='PENDING'")) {
                ps.setInt(1, guildId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) invitees.add(Ids.parse(rs.getString(1)));
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE guild_invites SET status='REVOKED' WHERE guild_id=? AND status='PENDING'")) {
                ps.setInt(1, guildId);
                ps.executeUpdate();
            }
            AuditLog.write(conn, now, actor, byAdmin ? AuditLog.GADMIN_DISSOLVE : AuditLog.GUILD_DISSOLVE,
                    fund, snap.name(), "leader=" + leaderName + " refunded=" + fund);

            patch.changes.add(() -> cache.removeGuild(guildId));
            for (UUID u : invitees) patch.invites(u, loadInvites(conn, u, now));
            return Result.success(new DissolveResult(snap.name(), snap.leaderUuid(), leaderName, fund));
        });
    }

    // ---------- 转让会长（会长主动 / 管理员强制 / 30 天自动移交共用内核） ----------

    public CompletableFuture<Result<String>> transfer(int guildId, String actor, UUID newLeaderUuid,
                                                      boolean byAdmin, String auditAction, long now) {
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (!byAdmin && !isUuid(actor) ) {
                return Result.fail("guild.transfer-no-perm");
            }
            if (!byAdmin && !snap.isLeader(Ids.parse(actor))) {
                return Result.fail("guild.transfer-no-perm");
            }
            MemberView target = snap.member(newLeaderUuid);
            if (target == null) return Result.fail("guild.no-guild-target");
            if (target.uuid().equals(snap.leaderUuid())) return Result.fail("guild.self-guild-target");

            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE guild_members SET role='MEMBER' WHERE guild_id=? AND uuid=?")) {
                ps.setInt(1, guildId);
                ps.setString(2, Ids.fmt(snap.leaderUuid()));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE guild_members SET role='LEADER' WHERE guild_id=? AND uuid=?")) {
                ps.setInt(1, guildId);
                ps.setString(2, Ids.fmt(newLeaderUuid));
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE guilds SET leader_uuid=? WHERE id=?")) {
                ps.setString(1, Ids.fmt(newLeaderUuid));
                ps.setInt(2, guildId);
                ps.executeUpdate();
            }
            String newLeaderName = Ledger.nameOf(conn, newLeaderUuid);
            AuditLog.write(conn, now, actor, auditAction, null, snap.name(),
                    "new_leader=" + newLeaderName);
            patch.guild(loadSnapshot(conn, guildId));
            return Result.success(newLeaderName);
        });
    }

    private boolean isUuid(String s) {
        try {
            Ids.parse(s);
            return true;
        } catch (IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }

    /** 仅在活跃成员中择人；所有人均失联时原会长不变。 */
    public CompletableFuture<List<TransferNotice>> autoTransferDue(long now, long offlineMillis) {
        if (offlineMillis <= 0 || now < offlineMillis) return CompletableFuture.completedFuture(List.of());
        long cutoff = now - offlineMillis;
        return update((conn, patch) -> {
            List<TransferNotice> notices = new ArrayList<>();
            List<Integer> due = new ArrayList<>();
            try (var ps = conn.prepareStatement("""
                    SELECT g.id FROM guilds g JOIN players p ON p.uuid=g.leader_uuid
                    WHERE g.dissolved=0 AND p.last_seen BETWEEN 0 AND ?
                    """)) {
                ps.setLong(1, cutoff);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) due.add(rs.getInt(1));
                }
            }
            for (int id : due) {
                GuildSnapshot snap = loadSnapshot(conn, id);
                if (snap == null || snap.roleOf(snap.leaderUuid()) != Role.LEADER) continue;
                UUID successor = pickSuccessor(conn, id, cutoff, now);
                if (successor == null) continue;

                UUID oldLeader = snap.leaderUuid();
                transferWithinTx(conn, snap.id(), oldLeader, successor, now,
                        AuditLog.LEADER_AUTOTRANSFER, "server");
                patch.guild(loadSnapshot(conn, snap.id()));
                notices.add(new TransferNotice(snap.id(), snap.name(), oldLeader,
                        Ledger.nameOf(conn, successor)));
            }
            return Result.success(notices);
        }).thenApply(r -> {
            if (!r.ok) throw new IllegalStateException("会长离线检查失败: " + r.code);
            return r.value;
        });
    }

    private void transferWithinTx(Connection conn, int guildId, UUID oldLeader, UUID newLeader,
                                  long now, String action, String actor) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guild_members SET role='MEMBER' WHERE guild_id=? AND uuid=?")) {
            ps.setInt(1, guildId);
            ps.setString(2, Ids.fmt(oldLeader));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guild_members SET role='LEADER' WHERE guild_id=? AND uuid=?")) {
            ps.setInt(1, guildId);
            ps.setString(2, Ids.fmt(newLeader));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guilds SET leader_uuid=? WHERE id=?")) {
            ps.setString(1, Ids.fmt(newLeader));
            ps.setInt(2, guildId);
            ps.executeUpdate();
        }
        AuditLog.write(conn, now, actor, action, null, String.valueOf(guildId),
                "old=" + oldLeader + " new=" + newLeader);
    }

    private UUID pickSuccessor(Connection conn, int guildId, long cutoff, long now) throws SQLException {
        try (var ps = conn.prepareStatement("""
                SELECT m.uuid FROM guild_members m JOIN players p ON p.uuid=m.uuid
                WHERE m.guild_id=? AND m.role IN ('OFFICER','MEMBER') AND p.last_seen>? AND p.last_seen<=?
                ORDER BY (m.role='OFFICER') DESC, p.last_seen DESC, m.uuid LIMIT 1
                """)) {
            ps.setInt(1, guildId);
            ps.setLong(2, cutoff);
            ps.setLong(3, now);
            try (var rs = ps.executeQuery()) {
                return rs.next() ? Ids.parse(rs.getString(1)) : null;
            }
        }
    }

    // ---------- 升职 / 降职（仅会长，§3.4） ----------

    public CompletableFuture<Result<String>> promote(int guildId, UUID actor, UUID target, long now) {
        GuildRules r = rules.get();
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (!snap.isLeader(actor)) return Result.fail("guild.promote-no-perm");
            MemberView tv = snap.member(target);
            if (tv == null) return Result.fail("guild.no-guild-target");
            if (tv.role() != Role.MEMBER) return Result.fail("guild.promote-no-perm");
            if (snap.officerCount() >= r.officerLimit()) {
                return Result.fail("guild.promote-officer-full", r.officerLimit());
            }
            setMemberRole(conn, guildId, target, Role.OFFICER);
            String name = Ledger.nameOf(conn, target);
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.GUILD_PROMOTE, null,
                    Ids.fmt(target), "to=OFFICER");
            patch.guild(loadSnapshot(conn, guildId));
            return Result.success(name);
        });
    }

    public CompletableFuture<Result<String>> demote(int guildId, UUID actor, UUID target, long now) {
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (!snap.isLeader(actor)) return Result.fail("guild.demote-no-perm");
            MemberView tv = snap.member(target);
            if (tv == null) return Result.fail("guild.no-guild-target");
            if (tv.role() != Role.OFFICER) return Result.fail("guild.demote-not-officer");
            setMemberRole(conn, guildId, target, Role.MEMBER);
            String name = Ledger.nameOf(conn, target);
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.GUILD_DEMOTE, null,
                    Ids.fmt(target), "to=MEMBER");
            patch.guild(loadSnapshot(conn, guildId));
            return Result.success(name);
        });
    }

    private void setMemberRole(Connection conn, int guildId, UUID member, Role role) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guild_members SET role=? WHERE guild_id=? AND uuid=?")) {
            ps.setString(1, role.name());
            ps.setInt(2, guildId);
            ps.setString(3, Ids.fmt(member));
            ps.executeUpdate();
        }
    }

    // ---------- 邀请（§3.3/§8.1：会长/干部发出、5 分钟过期、已有公会无效、24h 踢人冷却） ----------

    public CompletableFuture<Result<InviteResult>> invite(int guildId, UUID inviter, UUID target, long now) {
        GuildRules r = rules.get();
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            Role inviterRole = snap.roleOf(inviter);
            if (inviterRole == null || inviterRole.rank() < Role.OFFICER.rank()) {
                return Result.fail("guild.invite-no-perm");
            }
            if (inviter.equals(target)) return Result.fail("guild.self-guild-target");
            if (!Ledger.accountExists(conn, target)) return Result.fail("guild.target-unknown");

            String inGuild = guildNameOfMember(conn, target);
            if (inGuild != null) return Result.fail("guild.invite-target-in-guild", inGuild);
            if (r.kickCooldownEnabled()) {
                Long kickedAt = kickCooldownAt(conn, target);
                if (kickedAt != null && kickedAt + r.kickCooldownMillis() > now) {
                    return Result.fail("guild.invite-target-cooldown");
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT 1 FROM guild_invites WHERE guild_id=? AND invitee_uuid=? "
                            + "AND status='PENDING' AND expires_at>?")) {
                ps.setInt(1, guildId);
                ps.setString(2, Ids.fmt(target));
                ps.setLong(3, now);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) return Result.fail("guild.invite-duplicate");
                }
            }
            int minutes = (int) Math.max(1, r.inviteExpireMillis() / 60000L);
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO guild_invites(guild_id, invitee_uuid, inviter_uuid, created_at, expires_at) "
                            + "VALUES(?,?,?,?,?)")) {
                ps.setInt(1, guildId);
                ps.setString(2, Ids.fmt(target));
                ps.setString(3, Ids.fmt(inviter));
                ps.setLong(4, now);
                ps.setLong(5, now + r.inviteExpireMillis());
                ps.executeUpdate();
            }
            AuditLog.write(conn, now, Ids.fmt(inviter), AuditLog.GUILD_INVITE, null,
                    Ids.fmt(target), "guild=" + snap.name());
            patch.invites(target, loadInvites(conn, target, now));
            return Result.success(new InviteResult(snap.name(), snap.tag(), minutes));
        });
    }

    /** 接受邀请；preferredGuildId 为 null 且仅有 1 份有效邀请时直接接受。 */
    public CompletableFuture<Result<AcceptResult>> accept(UUID invitee, Integer preferredGuildId, long now) {
        GuildRules r = rules.get();
        return update((conn, patch) -> {
            List<InviteView> valid = loadInvites(conn, invitee, now);
            if (valid.isEmpty()) {
                return hasAnyInvite(conn, invitee) ? Result.fail("guild.invite-expired")
                        : Result.fail("guild.invite-none");
            }
            InviteView pick;
            if (preferredGuildId != null) {
                pick = valid.stream().filter(v -> v.guildId() == preferredGuildId).findFirst().orElse(null);
                if (pick == null) return Result.fail("guild.invite-none");
            } else {
                if (valid.size() > 1) return Result.fail("guild.invite-multiple");
                pick = valid.get(0);
            }
            String inGuild = guildNameOfMember(conn, invitee);
            if (inGuild != null) return Result.fail("guild.already-in", inGuild);
            GuildSnapshot snap = loadSnapshot(conn, pick.guildId());
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (snap.memberCount() >= r.maxMembers()) {
                return Result.fail("guild.invite-full", r.maxMembers());
            }

            markInvite(conn, pick.inviteId(), "ACCEPTED");
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO guild_members(guild_id, uuid, role, joined_at) VALUES(?,?,'MEMBER',?)")) {
                ps.setInt(1, pick.guildId());
                ps.setString(2, Ids.fmt(invitee));
                ps.setLong(3, now);
                ps.executeUpdate();
            }
            AuditLog.write(conn, now, Ids.fmt(invitee), AuditLog.GUILD_INVITE_ACCEPT, null,
                    Ids.fmt(invitee), "guild=" + pick.guildName());
            GuildSnapshot fresh = loadSnapshot(conn, pick.guildId());
            patch.guild(fresh);
            patch.invites(invitee, loadInvites(conn, invitee, now));
            return Result.success(new AcceptResult(fresh.name(), fresh.memberCount()));
        });
    }

    public CompletableFuture<Result<String>> decline(UUID invitee, Integer preferredGuildId, long now) {
        return update((conn, patch) -> {
            List<InviteView> valid = loadInvites(conn, invitee, now);
            if (valid.isEmpty()) {
                return Result.fail(hasAnyInvite(conn, invitee)
                        ? "guild.invite-expired" : "guild.invite-none");
            }
            InviteView pick;
            if (preferredGuildId != null) {
                pick = valid.stream().filter(v -> v.guildId() == preferredGuildId).findFirst().orElse(null);
                if (pick == null) return Result.fail("guild.invite-none");
            } else {
                if (valid.size() > 1) return Result.fail("guild.invite-multiple");
                pick = valid.get(0);
            }
            markInvite(conn, pick.inviteId(), "DECLINED");
            AuditLog.write(conn, now, Ids.fmt(invitee), AuditLog.GUILD_INVITE_DECLINE, null,
                    Ids.fmt(invitee), "guild=" + pick.guildName());
            patch.invites(invitee, loadInvites(conn, invitee, now));
            return Result.success(pick.guildName());
        });
    }

    // ---------- 踢人（§3.4/§8.1：会长/干部，干部仅踢成员；24h 全服冷却） ----------

    public CompletableFuture<Result<String>> kick(int guildId, UUID actor, UUID target, long now) {
        GuildRules r = rules.get();
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            Role actorRole = snap.roleOf(actor);
            if (actorRole == null || actorRole.rank() < Role.OFFICER.rank()) {
                return Result.fail("guild.kick-no-perm");
            }
            MemberView tv = snap.member(target);
            if (tv == null) return Result.fail("guild.no-guild-target");
            if (tv.uuid().equals(actor)) return Result.fail("guild.self-guild-target");
            if (actorRole == Role.OFFICER && tv.role() != Role.MEMBER) {
                return Result.fail("guild.kick-no-perm");
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM guild_members WHERE guild_id=? AND uuid=?")) {
                ps.setInt(1, guildId);
                ps.setString(2, Ids.fmt(target));
                ps.executeUpdate();
            }
            if (r.kickCooldownEnabled()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO kick_cooldowns(uuid, kicked_at) VALUES(?,?) "
                                + "ON CONFLICT(uuid) DO UPDATE SET kicked_at=excluded.kicked_at")) {
                    ps.setString(1, Ids.fmt(target));
                    ps.setLong(2, now);
                    ps.executeUpdate();
                }
                patch.cooldown(target, now);
            }
            String name = Ledger.nameOf(conn, target);
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.GUILD_KICK, null,
                    Ids.fmt(target), "guild=" + snap.name());
            patch.guild(loadSnapshot(conn, guildId));
            return Result.success(name);
        });
    }

    // ---------- 退会（会长需先转让，§3.3） ----------

    public CompletableFuture<Result<String>> leave(int guildId, UUID member, long now) {
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (snap.isLeader(member)) return Result.fail("guild.leave-leader");
            if (snap.member(member) == null) return Result.fail("guild.no-guild-target");
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM guild_members WHERE guild_id=? AND uuid=?")) {
                ps.setInt(1, guildId);
                ps.setString(2, Ids.fmt(member));
                ps.executeUpdate();
            }
            String name = Ledger.nameOf(conn, member);
            AuditLog.write(conn, now, Ids.fmt(member), AuditLog.GUILD_LEAVE, null, snap.name(), null);
            patch.guild(loadSnapshot(conn, guildId));
            return Result.success(name);
        });
    }

    // ---------- 抽成费率设置（仅会长；0~5% 步进 0.001，会长免收，§3.8） ----------

    public CompletableFuture<Result<Integer>> setFee(int guildId, UUID actor, boolean officer,
                                                     int permille, long now) {
        // 服务层统一校验（网页 API 与游戏内命令共用本入口）：0~5%，步进 1‰（整数 permille 本身即步进）。
        // 此前只有游戏内命令经 Money.parsePermille 校验，网页可直接传任意整数。
        if (permille < 0 || permille > 50) {
            return CompletableFuture.completedFuture(Result.fail("guild.fee-invalid"));
        }
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (!snap.isLeader(actor)) return Result.fail("guild.fee-no-perm");
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE guilds SET " + (officer ? "officer_fee_permille" : "member_fee_permille")
                            + "=? WHERE id=?")) {
                ps.setInt(1, permille);
                ps.setInt(2, guildId);
                ps.executeUpdate();
            }
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.GUILD_FEE_SET, null, snap.name(),
                    (officer ? "officer" : "member") + "=" + permille);
            patch.guild(loadSnapshot(conn, guildId));
            return Result.success(permille);
        });
    }

    // ---------- 资金池存入/捐献（全员；存入即属公会、不可提取，§3.7） ----------

    public CompletableFuture<Result<DonateResult>> donate(int guildId, UUID donor, long cents, long now) {
        return update((conn, patch) -> {
            GuildSnapshot snap = loadSnapshot(conn, guildId);
            if (snap == null) return Result.fail("guild.guild-not-found");
            if (!Ledger.accountExists(conn, donor)) return Result.fail("guild.target-unknown");
            if (snap.member(donor) == null) return Result.fail("guild.not-in");
            if (cents <= 0 || cents > Long.MAX_VALUE - snap.fundCents()) return Result.fail("guild.deposit-invalid");
            if (!Ledger.tryWithdraw(conn, donor, cents)) {
                return Result.fail("guild.deposit-insufficient", Money.format(Ledger.balanceOf(conn, donor)));
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE guilds SET fund_cents = fund_cents + ? WHERE id=?")) {
                ps.setLong(1, cents);
                ps.setInt(2, guildId);
                if (ps.executeUpdate() != 1) throw new SQLException("公会捐款未入账");
            }
            AuditLog.write(conn, now, Ids.fmt(donor), AuditLog.FUND_DONATE, cents,
                    snap.name(), "type=deposit");
            GuildSnapshot fresh = loadSnapshot(conn, guildId);
            patch.guild(fresh);
            AccountView account = loadAccount(conn, donor);
            patch.account(account);
            return Result.success(new DonateResult(fresh.fundCents(), account.balanceCents()));
        });
    }

    // ---------- 资金池支出通道（Phase 2 租金，决策 D-008；存入通道见 donate） ----------

    /**
     * 事务内资金池扣款（§3.4/§5.2）： fund_cents ≥ 扣款额才成功，资金池永不为负
     * （WHERE 条件 + CHECK 双保险）。必须由调用方在写队列事务内调用，
     * 审计与业务变更同事务（§11.3/§11.7）。
     *
     * @return false = 资金不足或公会不存在（事务内回滚由调用方决定）
     */
    public static boolean tryPayFund(Connection conn, int guildId, long cents, long now,
                                     String actor, String action, String detail) throws SQLException {
        if (cents <= 0) throw new IllegalArgumentException("cents must be positive");
        int updated;
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guilds SET fund_cents = fund_cents - ? "
                        + "WHERE id=? AND dissolved=0 AND fund_cents >= ?")) {
            ps.setLong(1, cents);
            ps.setInt(2, guildId);
            ps.setLong(3, cents);
            updated = ps.executeUpdate();
        }
        if (updated != 1) return false;
        AuditLog.write(conn, now, actor, action, cents, "guild:" + guildId, detail);
        return true;
    }

    /**
     * 事务内资金池退款/入账（领地主动退租退款等，决策 D-044）：fund_cents += cents 并写审计。
     * 与 tryPayFund 对称；cents ≤ 0 时仅写零额审计（保留动作痕迹）或不写。
     */
    public static void creditFund(Connection conn, int guildId, long cents, long now,
                                  String actor, String action, String detail) throws SQLException {
        if (cents <= 0) {
            AuditLog.write(conn, now, actor, action, 0L, "guild:" + guildId, detail);
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guilds SET fund_cents = fund_cents + ? WHERE id=? AND dissolved=0 AND fund_cents <= ?")) {
            ps.setLong(1, cents);
            ps.setInt(2, guildId);
            ps.setLong(3, Long.MAX_VALUE - cents);
            if (ps.executeUpdate() != 1) throw new SQLException("公会不存在或资金池余额超限");
        }
        AuditLog.write(conn, now, actor, action, cents, "guild:" + guildId, detail);
    }

    // ---------- 查询辅助 ----------
    /** 刷新某人邀请缓存（登录时）。 */
    public CompletableFuture<Void> refreshInvites(UUID uuid, long now) {
        return queue.submit(conn -> {
            cache.setInvites(uuid, loadInvites(conn, uuid, now));
            return Result.success(null);
        }).thenApply(r -> null);
    }

    /** 按名/标签唯一性查询（创建前友好提示；权威校验在 create 事务内）。 */
    public CompletableFuture<Boolean> nameOrTagTaken(String name, String tag) {
        return queue.submit(conn -> Result.success(guildExistsByNameOrTag(conn, name, tag)))
                .thenApply(r -> r.value);
    }

    // ---------- 私有：行级工具 ----------

    private static AccountView loadAccount(Connection conn, UUID player) throws SQLException {
        try (var ps = conn.prepareStatement("SELECT name, balance_cents, last_seen FROM players WHERE uuid=?")) {
            ps.setString(1, Ids.fmt(player));
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) throw new SQLException("公会成员账户不存在");
                return new AccountView(player, rs.getString(1), rs.getLong(2), rs.getLong(3));
            }
        }
    }

    private static long lastInsertRowId(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT last_insert_rowid()");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : -1L;
        }
    }

    /** 名字/标签唯一性只看未解散的公会：解散即释放，名字和标签可被新公会重新使用（D-032）。 */
    private static boolean guildExistsByNameOrTag(Connection conn, String name, String tag) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM guilds WHERE (name=? COLLATE NOCASE OR tag=? COLLATE NOCASE) AND dissolved=0")) {
            ps.setString(1, name);
            ps.setString(2, tag);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    // ---------- 解散后的占位名（D-032） ----------
    // guilds.name / tag 是全表唯一约束（含已解散的行），而迁移约定只增不改、不能重建表，
    // 所以"释放名字"的做法是把已解散的那一行改成占位名（原名#编号），原名和标签留给新公会。
    // 原名在审计日志（GUILD_DISSOLVE）和公会编号里都查得到。

    /**
     * 把一行公会记录的名字、标签改成占位名。
     *
     * @return 该行新的占位名
     */
    private static String renameToTombstone(Connection conn, int guildId, String name, String tag)
            throws SQLException {
        String deadName = tombstone(conn, "name", name, guildId);
        String deadTag = tombstone(conn, "tag", tag, guildId);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guilds SET name=?, tag=? WHERE id=?")) {
            ps.setString(1, deadName);
            ps.setString(2, deadTag);
            ps.setInt(3, guildId);
            ps.executeUpdate();
        }
        return deadName;
    }

    /** 占位名 = 原名 + "#" + 公会编号；万一已被占用（有人恰好取了这个名）就再追加 "#" 直到不冲突。 */
    private static String tombstone(Connection conn, String column, String value, int guildId)
            throws SQLException {
        String candidate = value + "#" + guildId;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM guilds WHERE " + column + "=? COLLATE NOCASE")) {
            while (true) {
                ps.setString(1, candidate);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return candidate;
                }
                candidate += "#";
            }
        }
    }

    /** 新公会要用的名字/标签若被已解散的旧行占着，让这些行改用占位名（列限定与新行会撞的唯一键一致）。 */
    private static void tombstoneHolders(Connection conn, String name, String tag) throws SQLException {
        List<String[]> holders = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, name, tag FROM guilds WHERE dissolved=1 "
                        + "AND (name=? COLLATE NOCASE OR tag=? COLLATE NOCASE)")) {
            ps.setString(1, name);
            ps.setString(2, tag);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) holders.add(new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
            }
        }
        for (String[] h : holders) renameToTombstone(conn, Integer.parseInt(h[0]), h[1], h[2]);
    }

    private static String guildNameOfMember(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT g.name FROM guild_members m JOIN guilds g ON g.id=m.guild_id WHERE m.uuid=?")) {
            ps.setString(1, Ids.fmt(uuid));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static Long kickCooldownAt(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT kicked_at FROM kick_cooldowns WHERE uuid=?")) {
            ps.setString(1, Ids.fmt(uuid));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    private static void markInvite(Connection conn, int inviteId, String status) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE guild_invites SET status=? WHERE id=?")) {
            ps.setString(1, status);
            ps.setInt(2, inviteId);
            ps.executeUpdate();
        }
    }

    private static boolean hasAnyInvite(Connection conn, UUID invitee) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM guild_invites WHERE invitee_uuid=? LIMIT 1")) {
            ps.setString(1, Ids.fmt(invitee));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** 有效（PENDING 且未过期）邀请列表；时间基准由调用方传入（可测试时钟）。 */
    private static List<InviteView> loadInvites(Connection conn, UUID invitee, long now) throws SQLException {
        List<InviteView> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT i.id, i.guild_id, g.name, g.tag, i.inviter_uuid, i.expires_at "
                        + "FROM guild_invites i JOIN guilds g ON g.id=i.guild_id "
                        + "WHERE i.invitee_uuid=? AND i.status='PENDING' AND i.expires_at>? "
                        + "ORDER BY i.expires_at")) {
            ps.setString(1, Ids.fmt(invitee));
            ps.setLong(2, now);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new InviteView(rs.getInt(1), rs.getInt(2), rs.getString(3),
                            rs.getString(4), Ids.parse(rs.getString(5)), rs.getLong(6)));
                }
            }
        }
        return list;
    }

    /** 快照只读访问（事务内）：供跨服务缓存同步（LandService 扣资金池后回填公会快照）。 */
    public static GuildSnapshot snapshotOf(Connection conn, int guildId) throws SQLException {
        return loadSnapshot(conn, guildId);
    }

    private static GuildSnapshot loadSnapshot(Connection conn, int guildId) throws SQLException {
        String name, tag;
        long fund, createdAt;
        int officerFee, memberFee;
        UUID leader;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT name, tag, fund_cents, officer_fee_permille, member_fee_permille, "
                        + "leader_uuid, created_at FROM guilds WHERE id=? AND dissolved=0")) {
            ps.setInt(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                name = rs.getString(1);
                tag = rs.getString(2);
                fund = rs.getLong(3);
                officerFee = rs.getInt(4);
                memberFee = rs.getInt(5);
                leader = Ids.parse(rs.getString(6));
                createdAt = rs.getLong(7);
            }
        }
        Map<UUID, MemberView> members = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT m.uuid, m.role, m.joined_at, IFNULL(p.name,'?') FROM guild_members m "
                        + "LEFT JOIN players p ON p.uuid=m.uuid WHERE m.guild_id=?")) {
            ps.setInt(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    members.put(Ids.parse(rs.getString(1)),
                            new MemberView(Ids.parse(rs.getString(1)), rs.getString(4),
                                    Role.of(rs.getString(2)), rs.getLong(3)));
                }
            }
        }
        return new GuildSnapshot(guildId, name, tag, fund, officerFee, memberFee, leader,
                createdAt, members);
    }
}
