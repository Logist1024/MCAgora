package dev.mcagora.land;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.guild.GuildService;
import dev.mcagora.guild.Role;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.DayKey;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 领地领域服务（决策 D-039~D-046）：主世界按区块租地 / 续租 / 自动续费开关 / 日结（补跑幂等）/
 * 主动退租 / 释放（到期、宽限、解散、管理员）。
 *
 * <p>地块标识为 64 位区块 key（{@link ChunkMath}）；cx / cz 为区块坐标（可为负）。
 * 一致性约定同 GuildService：所有变更 = 写队列单事务（权威校验+变更+审计+通知标记），
 * 内存租约缓存仅在 COMMIT 成功后由队列线程打补丁。本类无 Bukkit 依赖。</p>
 *
 * <p>释放不再清空容器（决策 D-043）：到期 / 宽限 / 解散 / 管理员释放均直接删除租约并通知，
 * 主世界原有建筑与容器原样保留（信任制，纠纷人工处理）。</p>
 */
public final class LandService {

    // 通知 kind（guild_notify (guild_id, kind, day) 按日去重；kind 编码地块 key）
    public static final String NOTIFY_EXPIRE_2 = "LAND_EXPIRE_2:";
    public static final String NOTIFY_EXPIRE_1 = "LAND_EXPIRE_1:";
    public static final String NOTIFY_GRACE = "LAND_GRACE:";
    public static final String NOTIFY_RELEASE = "LAND_RELEASE:";

    /** 结算报告：需主线程派发的通知 + 已释放的区块 key。 */
    public record LandNotice(int guildId, long plotKey, String kind, String day) {}
    public record SettlementReport(int leasesProcessed, List<LandNotice> notices,
                                   List<Long> releasedPlots) {}
    /** 管理员强制释放的结果：区块 key + 待派发的通知。 */
    public record AdminRelease(long plotKey, List<LandNotice> notices) {}
    /** 解散/回收结果：已释放区块 key + 需派发给成员的通知。 */
    public record ReleaseOutcome(List<Long> plots, List<LandNotice> notices) {}
    public record RentResult(long plotKey, String tier, int days, long paidCents,
                             String paidUntilDay) {}
    public record UnrentResult(long plotKey, int refundDays, long refundCents) {}

    private final Database db;
    private final WriteQueue queue;
    private final Supplier<LandRules> rules;
    private final Supplier<ZoneId> zone;

    /** plotKey → 租约快照；guildId → plotKey 集合。仅队列线程在 COMMIT 成功后更新。 */
    private final Map<Long, LeaseView> byPlot = new ConcurrentHashMap<>();
    private final Map<Integer, List<Long>> byGuild = new ConcurrentHashMap<>();

    /** 待应用缓存补丁（仅队列线程访问；afterCommitPatch 中消费）。null=行已删除。 */
    private final java.util.LinkedHashMap<Long, LeaseView> pendingPatches = new java.util.LinkedHashMap<>();
    /** 事务内受影响公会快照（资金池可能已变动，须回填公会缓存）。 */
    private final java.util.LinkedHashMap<Integer, dev.mcagora.cache.Views.GuildSnapshot> pendingGuildSnaps =
            new java.util.LinkedHashMap<>();

    public LandService(Database db, WriteQueue queue, Supplier<LandRules> rules,
                       Supplier<ZoneId> zone,
                       java.util.function.Consumer<dev.mcagora.cache.Views.GuildSnapshot> guildCachePut) {
        this.db = db;
        this.queue = queue;
        this.rules = rules;
        this.zone = zone;
        this.cacheGuild = guildCachePut;
    }

    // ---------- 启动全量加载 ----------

    public void loadCacheNow() throws Exception {
        queue.joinNow(conn -> {
            byPlot.clear();
            byGuild.clear();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT plot_id, cx, cz, guild_id, tier, auto_renew, paid_until_day, "
                            + "grace_until_day, state, last_settled_day, rented_at FROM land_leases")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        LeaseView v = toView(readLease(rs));
                        byPlot.put(v.plotKey(), v);
                        byGuild.computeIfAbsent(v.guildId(), k -> new ArrayList<>()).add(v.plotKey());
                    }
                }
            }
            return Result.success(null);
        });
    }

    // ---------- 租地（会长/干部代付） ----------

    public CompletableFuture<Result<RentResult>> rent(int guildId, UUID actor,
                                                      int cx, int cz, int days,
                                                      boolean premium, long now) {
        LandRules r = rules.get();
        if (days < 1 || days > r.maxPrepaidDays()) {
            return CompletableFuture.completedFuture(
                    Result.fail("land.days-invalid", 1, r.maxPrepaidDays()));
        }
        if (!ChunkMath.valid(cx, cz)) {
            return CompletableFuture.completedFuture(Result.fail("land.plot-invalid"));
        }
        final long plotKey = ChunkMath.keyOf(cx, cz);
        // 禁租圈：区块矩形到世界出生点的最近距离 < spawnRentRadius → 拒绝（决策 D-040）
        if (r.spawnRentRadius() > 0
                && chunkDistanceTo(cx, cz, r.spawnX(), r.spawnZ()) < r.spawnRentRadius()) {
            return CompletableFuture.completedFuture(
                    Result.fail("land.too-close-spawn", r.spawnRentRadius()));
        }
        String tier = premium ? LeaseView.TIER_PREMIUM : LeaseView.TIER_NORMAL;
        return submitLandTx(conn -> {
            if (!officerOrAbove(conn, guildId, actor)) return Result.fail("land.no-perm");
            if (leaseRow(conn, plotKey) != null) return Result.fail("land.plot-taken");
            int limit = premium ? r.maxPremiumPerGuild() : r.maxNormalPerGuild();
            if (limit > 0 && countTierPlots(conn, guildId, tier) >= limit) {
                return Result.fail(premium ? "land.limit-premium" : "land.limit-normal", limit);
            }
            long cost = (long) days * r.rentCents(tier);
            if (!GuildService.tryPayFund(conn, guildId, cost, now, Ids.fmt(actor),
                    AuditLog.LAND_RENT, "plot=" + plotKey + " cx=" + cx + " cz=" + cz
                            + " days=" + days + " tier=" + tier)) {
                return Result.fail("land.fund-insufficient", Money.format(cost));
            }
            String today = DayKey.of(now, zone.get());
            String paidUntil = DayKey.plusDays(today, days - 1);
            insertLease(conn, plotKey, cx, cz, guildId, tier, r.autoRenewDefault(),
                    paidUntil, today, now);
            patchCacheInTx(conn, plotKey);
            return Result.success(new RentResult(plotKey, tier, days, cost, paidUntil));
        });
    }

    // ---------- 手动续租（ACTIVE 内顺延 / GRACE 恢复） ----------

    public CompletableFuture<Result<RentResult>> renew(int guildId, UUID actor, long plotKey,
                                                       int days, long now) {
        LandRules r = rules.get();
        if (days < 1 || days > r.maxPrepaidDays()) {
            return CompletableFuture.completedFuture(
                    Result.fail("land.days-invalid", 1, r.maxPrepaidDays()));
        }
        return submitLandTx(conn -> {
            if (!officerOrAbove(conn, guildId, actor)) return Result.fail("land.no-perm");
            LeaseRow lease = leaseRow(conn, plotKey);
            if (lease == null) return Result.fail("land.plot-free");
            if (lease.guildId != guildId) return Result.fail("land.not-owner");
            if (LeaseView.RELEASING.equals(lease.state)) return Result.fail("land.releasing");
            String today = DayKey.of(now, zone.get());
            String newPaid;
            boolean fromGrace = LeaseView.GRACE.equals(lease.state)
                    || DayKey.diffDays(today, lease.paidUntilDay) > 0;
            if (fromGrace) {
                newPaid = DayKey.plusDays(today, days - 1);
            } else {
                newPaid = DayKey.plusDays(lease.paidUntilDay, days);
                if (DayKey.diffDays(newPaid, today) + 1 > r.maxPrepaidDays()) {
                    return Result.fail("land.prepaid-cap", r.maxPrepaidDays());
                }
            }
            long cost = (long) days * r.rentCents(lease.tier);
            if (!GuildService.tryPayFund(conn, guildId, cost, now, Ids.fmt(actor),
                    AuditLog.LAND_RENEW_MANUAL, "plot=" + plotKey + " days=" + days
                            + " paid_until=" + newPaid)) {
                return Result.fail("land.fund-insufficient", Money.format(cost));
            }
            updateLease(conn, plotKey, lease.tier, lease.autoRenew, newPaid, null,
                    LeaseView.ACTIVE, lease.lastSettledDay, now);
            patchCacheInTx(conn, plotKey);
            return Result.success(new RentResult(plotKey, lease.tier, days, cost, newPaid));
        });
    }

    // ---------- 自动续费开关 ----------

    public CompletableFuture<Result<Boolean>> setAuto(int guildId, UUID actor, long plotKey,
                                                      boolean on, long now) {
        return submitLandTx(conn -> {
            if (!officerOrAbove(conn, guildId, actor)) return Result.fail("land.no-perm");
            LeaseRow lease = leaseRow(conn, plotKey);
            if (lease == null) return Result.fail("land.plot-free");
            if (lease.guildId != guildId) return Result.fail("land.not-owner");
            updateLease(conn, plotKey, lease.tier, on ? 1 : 0, lease.paidUntilDay,
                    lease.graceUntilDay, lease.state, lease.lastSettledDay, now);
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.LAND_AUTO_SET, null,
                    "plot:" + plotKey, "auto_renew=" + on);
            patchCacheInTx(conn, plotKey);
            return Result.success(on);
        });
    }

    // ---------- 主动退租（决策 D-044：剩余整天数 × 日租退入公会资金池） ----------

    public CompletableFuture<Result<UnrentResult>> unrent(int guildId, UUID actor, long plotKey,
                                                          long now) {
        return submitLandTx(conn -> {
            if (!officerOrAbove(conn, guildId, actor)) return Result.fail("land.no-perm");
            LeaseRow lease = leaseRow(conn, plotKey);
            if (lease == null) return Result.fail("land.plot-free");
            if (lease.guildId != guildId) return Result.fail("land.not-owner");
            String today = DayKey.of(now, zone.get());
            int refundDays = Math.max(0, DayKey.diffDays(lease.paidUntilDay, today));
            long refund = refundDays * rules.get().rentCents(lease.tier);
            if (refund > 0) {
                GuildService.creditFund(conn, guildId, refund, now, Ids.fmt(actor),
                        AuditLog.LAND_UNRENT, "plot=" + plotKey + " days=" + refundDays
                                + " tier=" + lease.tier);
            } else {
                AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.LAND_UNRENT, 0L,
                        "plot:" + plotKey, "days=0 tier=" + lease.tier);
            }
            deleteLease(conn, plotKey);
            patchCacheInTx(conn, plotKey);
            // 退款改了资金池，需回填公会快照（行已删除，patchCacheInTx 不会带出公会快照）
            var snap = GuildService.snapshotOf(conn, guildId);
            if (snap != null) pendingGuildSnaps.put(guildId, snap);
            return Result.success(new UnrentResult(plotKey, refundDays, refund));
        });
    }

    // ---------- 日结（依据 last_settled_day 逐日补跑，幂等） ----------

    public CompletableFuture<SettlementReport> settleAll(long now) {
        List<LandNotice> notices = new ArrayList<>();
        List<Long> released = new ArrayList<>();
        int[] processed = new int[1];
        return submitLandTx(conn -> {
            String today = DayKey.of(now, zone.get());
            LandRules r = rules.get();
            List<LeaseRow> rows = allLeases(conn);
            for (LeaseRow lease : rows) {
                if (LeaseView.RELEASING.equals(lease.state)) continue;
                if (!guildActive(conn, lease.guildId)) {
                    processed[0]++;
                    releaseWithinTx(conn, lease, today, now, notices, released);
                    patchCacheInTx(conn, lease.plotKey);
                    continue;
                }
                if (DayKey.diffDays(today, lease.lastSettledDay) <= 0) continue;
                processed[0]++;
                settleLease(conn, lease, today, r, now, notices, released);
            }
            Result<SettlementReport> out = Result.success(new SettlementReport(
                    processed[0], List.copyOf(notices), List.copyOf(released)));
            notices.clear();
            released.clear();
            return out;
        }).thenApply(rr -> rr.ok ? rr.value
                : new SettlementReport(0, List.of(), List.of()));
    }

    /** 单条租约逐日推进（事务内）。 */
    private void settleLease(Connection conn, LeaseRow lease, String today, LandRules r,
                             long now, List<LandNotice> notices, List<Long> released)
            throws SQLException {
        String state = lease.state;
        String paidUntil = lease.paidUntilDay;
        String graceUntil = lease.graceUntilDay;
        boolean auto = lease.autoRenew == 1;
        long rent = r.rentCents(lease.tier);

        if (!guildActive(conn, lease.guildId)) {
            releaseWithinTx(conn, lease, DayKey.plusDays(lease.lastSettledDay, 1),
                    now, notices, released);
            patchCacheInTx(conn, lease.plotKey);
            return;
        }

        String lastSettled = lease.lastSettledDay;
        while (DayKey.diffDays(today, lastSettled) > 0) {
            String d = DayKey.plusDays(lastSettled, 1);
            switch (state) {
                case LeaseView.ACTIVE -> {
                    int gap = DayKey.diffDays(paidUntil, d);
                    if (gap == 2) {
                        markNotice(conn, lease.guildId, NOTIFY_EXPIRE_2 + lease.plotKey, d, notices);
                    } else if (gap == 1) {
                        markNotice(conn, lease.guildId, NOTIFY_EXPIRE_1 + lease.plotKey, d, notices);
                    }
                    if (DayKey.diffDays(d, paidUntil) > 0) {
                        if (auto) {
                            if (GuildService.tryPayFund(conn, lease.guildId, rent, now, "server",
                                    AuditLog.LAND_RENEW_AUTO,
                                    "plot=" + lease.plotKey + " day=" + d)) {
                                paidUntil = d;
                            } else {
                                AuditLog.write(conn, now, "server",
                                        AuditLog.LAND_RENEW_AUTO_FAIL, rent,
                                        "plot:" + lease.plotKey, "day=" + d + " enter_grace");
                                state = LeaseView.GRACE;
                                graceUntil = DayKey.plusDays(paidUntil, r.graceDays());
                                AuditLog.write(conn, now, "server", AuditLog.LAND_GRACE_ENTER,
                                        null, "plot:" + lease.plotKey, "grace_until=" + graceUntil);
                                markNotice(conn, lease.guildId, NOTIFY_GRACE + lease.plotKey,
                                        d, notices);
                            }
                        } else {
                            state = LeaseView.GRACE;
                            graceUntil = DayKey.plusDays(paidUntil, r.graceDays());
                            AuditLog.write(conn, now, "server", AuditLog.LAND_GRACE_ENTER,
                                    null, "plot:" + lease.plotKey, "grace_until=" + graceUntil);
                            markNotice(conn, lease.guildId, NOTIFY_GRACE + lease.plotKey,
                                    d, notices);
                        }
                    }
                }
                case LeaseView.GRACE -> {
                    if (DayKey.diffDays(d, graceUntil) > 0) {
                        releaseWithinTx(conn, lease, d, now, notices, released);
                        patchCacheInTx(conn, lease.plotKey);
                        return;
                    } else if (auto) {
                        if (GuildService.tryPayFund(conn, lease.guildId, rent, now, "server",
                                AuditLog.LAND_RENEW_AUTO,
                                "plot=" + lease.plotKey + " day=" + d + " retry")) {
                            paidUntil = d;
                            state = LeaseView.ACTIVE;
                            graceUntil = null;
                        } else {
                            AuditLog.write(conn, now, "server", AuditLog.LAND_RENEW_AUTO_FAIL,
                                    rent, "plot:" + lease.plotKey, "day=" + d + " retry_fail");
                        }
                    }
                }
                default -> { /* RELEASING：不参与日结 */ }
            }
            lastSettled = d;
        }

        updateLease(conn, lease.plotKey, lease.tier, auto ? 1 : 0, paidUntil, graceUntil,
                state, lastSettled, now);
        patchCacheInTx(conn, lease.plotKey);
    }

    /** 释放（事务内，决策 D-043）：直接删除租约 + 审计 + 通知，不清空容器。 */
    private void releaseWithinTx(Connection conn, LeaseRow lease, String day, long now,
                                 List<LandNotice> notices, List<Long> released)
            throws SQLException {
        deleteLease(conn, lease.plotKey);
        AuditLog.write(conn, now, "server", AuditLog.LAND_RELEASE, null,
                "plot:" + lease.plotKey, "guild=" + lease.guildId + " tier=" + lease.tier);
        AuditLog.write(conn, now, "server", AuditLog.LAND_RELEASE_DONE, null,
                "plot:" + lease.plotKey, "containers_kept");
        markNotice(conn, lease.guildId, NOTIFY_RELEASE + lease.plotKey, day, notices);
        released.add(lease.plotKey);
    }

    // ---------- 解散收回 / 启动对账 / 管理员强制释放 ----------

    /** 公会解散后收回名下全部区块（直接删租约，不清容器），返回已释放 key（兼容旧调用）。 */
    public CompletableFuture<List<Long>> releaseByGuild(int guildId, String actor, long now) {
        return releaseByGuildDetailed(guildId, actor, now).thenApply(ReleaseOutcome::plots);
    }

    /** 同上，并带回需派发给成员的通知（D-049：解散时也能通知成员）。 */
    public CompletableFuture<ReleaseOutcome> releaseByGuildDetailed(int guildId, String actor, long now) {
        return submitLandTx(conn -> {
            List<Long> plots = new ArrayList<>();
            List<LandNotice> notices = new ArrayList<>();
            for (LeaseRow lease : allLeases(conn)) {
                if (lease.guildId != guildId) continue;
                if (LeaseView.RELEASING.equals(lease.state)) {
                    deleteLease(conn, lease.plotKey);
                    plots.add(lease.plotKey);
                    patchCacheInTx(conn, lease.plotKey);
                    continue;
                }
                releaseWithinTx(conn, lease, DayKey.of(now, zone.get()), now, notices, plots);
                AuditLog.write(conn, now, actor, AuditLog.LAND_RELEASE, null,
                        "plot:" + lease.plotKey, "reason=guild_dissolved guild=" + guildId);
                patchCacheInTx(conn, lease.plotKey);
            }
            return Result.success(new ReleaseOutcome(plots, notices));
        }).thenApply(r -> r.ok ? r.value
                : new ReleaseOutcome(List.<Long>of(), List.<LandNotice>of()));
    }

    /**
     * 启动对账：① 旧版本遗留的 RELEASING 中间态直接删行（不再清容器）；
     * ② 所属公会已解散/不存在的租约补释放。返回已释放 key。
     */
    public CompletableFuture<List<Long>> reconcileOnBoot(long now) {
        return submitLandTx(conn -> {
            List<Long> plots = new ArrayList<>();
            List<LandNotice> notices = new ArrayList<>();
            for (LeaseRow lease : allLeases(conn)) {
                if (LeaseView.RELEASING.equals(lease.state)) {
                    deleteLease(conn, lease.plotKey);
                    plots.add(lease.plotKey);
                    patchCacheInTx(conn, lease.plotKey);
                    continue;
                }
                if (!guildActive(conn, lease.guildId)) {
                    releaseWithinTx(conn, lease, DayKey.of(now, zone.get()), now, notices, plots);
                    patchCacheInTx(conn, lease.plotKey);
                }
            }
            return Result.success(plots);
        }).thenApply(r -> r.ok ? r.value : List.<Long>of());
    }

    /** 管理员强制释放单个区块（不清容器，通知随结果返回）。 */
    public CompletableFuture<Result<AdminRelease>> releaseByAdmin(long plotKey, String actor, long now) {
        return submitLandTx(conn -> {
            LeaseRow lease = leaseRow(conn, plotKey);
            if (lease == null) return Result.fail("land.plot-free");
            if (LeaseView.RELEASING.equals(lease.state)) return Result.fail("land.releasing");
            List<LandNotice> notices = new ArrayList<>();
            List<Long> plots = new ArrayList<>();
            releaseWithinTx(conn, lease, DayKey.of(now, zone.get()), now, notices, plots);
            AuditLog.write(conn, now, actor, AuditLog.GADMIN_LAND_RELEASE, null,
                    "plot:" + plotKey, "guild=" + lease.guildId + " tier=" + lease.tier);
            patchCacheInTx(conn, plotKey);
            return Result.success(new AdminRelease(plotKey, List.copyOf(notices)));
        });
    }

    /** 登录提醒去重标记：每人每日 1 次（决策 D-010）。返回 true = 今日首次。 */
    public CompletableFuture<Boolean> markLoginNotice(int guildId, UUID player, long now) {
        return submitLandTx(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR IGNORE INTO guild_notify(guild_id, kind, day) VALUES(?,?,?)")) {
                ps.setInt(1, guildId);
                ps.setString(2, "LAND_LOGIN:" + Ids.fmt(player));
                ps.setString(3, DayKey.of(now, zone.get()));
                return Result.success(ps.executeUpdate() == 1);
            }
        }).thenApply(r -> r.ok && Boolean.TRUE.equals(r.value));
    }

    /** 旧版本兼容：删除遗留 RELEASING 行（不再清容器）；行不存在则无操作。 */
    public CompletableFuture<Result<Long>> completeRelease(long plotKey, long now) {
        return submitLandTx(conn -> {
            int n;
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM land_leases WHERE plot_id=? AND state='RELEASING'")) {
                ps.setLong(1, plotKey);
                n = ps.executeUpdate();
            }
            if (n == 1) {
                AuditLog.write(conn, now, "server", AuditLog.LAND_RELEASE_DONE, null,
                        "plot:" + plotKey, "legacy_releasing");
            }
            patchCacheInTx(conn, plotKey);
            return Result.success(plotKey);
        });
    }

    // ---------- 查询（读缓存，主线程安全） ----------

    public LeaseView lease(long plotKey) {
        return byPlot.get(plotKey);
    }

    public List<LeaseView> leasesOfGuild(int guildId) {
        List<Long> plots = byGuild.get(guildId);
        if (plots == null) return List.of();
        List<LeaseView> out = new ArrayList<>();
        for (long p : plots) {
            LeaseView v = byPlot.get(p);
            if (v != null) out.add(v);
        }
        return out;
    }

    /** 全部租约快照（网页地图用；只读）。 */
    public List<LeaseView> leasesOfAll() {
        return List.copyOf(byPlot.values());
    }

    /** 公会日租金总额（分）：动态预警线 = warnMultiplierDays × 此值（决策 D-009）。 */
    public long dailyRentOfGuild(int guildId) {
        LandRules r = rules.get();
        long sum = 0;
        for (LeaseView v : leasesOfGuild(guildId)) {
            if (LeaseView.RELEASING.equals(v.state())) continue;
            sum += r.rentCents(v.tier());
        }
        return sum;
    }

    // ---------- 事务内工具 ----------

    private record LeaseRow(long plotKey, int cx, int cz, int guildId, String tier, int autoRenew,
                            String paidUntilDay, String graceUntilDay, String state,
                            String lastSettledDay, long rentedAt) {}

    private static final String LEASE_COLS =
            "plot_id, cx, cz, guild_id, tier, auto_renew, paid_until_day, grace_until_day, "
                    + "state, last_settled_day, rented_at";

    private static LeaseRow readLease(ResultSet rs) throws SQLException {
        return new LeaseRow(rs.getLong(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                rs.getString(5), rs.getInt(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getLong(11));
    }

    private static LeaseView toView(LeaseRow row) {
        return new LeaseView(row.plotKey, row.cx, row.cz, row.guildId, row.tier,
                row.autoRenew == 1, row.paidUntilDay, row.graceUntilDay, row.state,
                row.lastSettledDay, row.rentedAt);
    }

    private static LeaseRow leaseRow(Connection conn, long plotKey) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT " + LEASE_COLS + " FROM land_leases WHERE plot_id=?")) {
            ps.setLong(1, plotKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readLease(rs) : null;
            }
        }
    }

    private static List<LeaseRow> allLeases(Connection conn) throws SQLException {
        List<LeaseRow> list = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT " + LEASE_COLS + " FROM land_leases ORDER BY plot_id")) {
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) list.add(readLease(rs));
            }
        }
        return list;
    }

    private static void insertLease(Connection conn, long plotKey, int cx, int cz, int guildId,
                                    String tier, boolean autoRenew, String paidUntil,
                                    String today, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO land_leases(plot_id, cx, cz, guild_id, tier, auto_renew, "
                        + "paid_until_day, grace_until_day, state, last_settled_day, rented_at, "
                        + "updated_at) VALUES(?,?,?,?,?,?,?,NULL,'ACTIVE',?,?,?)")) {
            ps.setLong(1, plotKey);
            ps.setInt(2, cx);
            ps.setInt(3, cz);
            ps.setInt(4, guildId);
            ps.setString(5, tier);
            ps.setInt(6, autoRenew ? 1 : 0);
            ps.setString(7, paidUntil);
            ps.setString(8, today);
            ps.setLong(9, now);
            ps.setLong(10, now);
            ps.executeUpdate();
        }
    }

    private static void updateLease(Connection conn, long plotKey, String tier, int autoRenew,
                                    String paidUntil, String graceUntil, String state,
                                    String lastSettled, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE land_leases SET tier=?, auto_renew=?, paid_until_day=?, "
                        + "grace_until_day=?, state=?, last_settled_day=?, updated_at=? "
                        + "WHERE plot_id=?")) {
            ps.setString(1, tier);
            ps.setInt(2, autoRenew);
            ps.setString(3, paidUntil);
            ps.setString(4, graceUntil);
            ps.setString(5, state);
            ps.setString(6, lastSettled);
            ps.setLong(7, now);
            ps.setLong(8, plotKey);
            ps.executeUpdate();
        }
    }

    private static void deleteLease(Connection conn, long plotKey) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM land_leases WHERE plot_id=?")) {
            ps.setLong(1, plotKey);
            ps.executeUpdate();
        }
    }

    /** 会长/干部校验（事务内权威）：非成员或公会已解散返回 false。 */
    private static boolean officerOrAbove(Connection conn, int guildId, UUID actor)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT m.role FROM guild_members m JOIN guilds g ON g.id=m.guild_id "
                        + "WHERE m.guild_id=? AND m.uuid=? AND g.dissolved=0")) {
            ps.setInt(1, guildId);
            ps.setString(2, Ids.fmt(actor));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                return Role.of(rs.getString(1)).rank() >= Role.OFFICER.rank();
            }
        }
    }

    private static boolean guildActive(Connection conn, int guildId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM guilds WHERE id=? AND dissolved=0")) {
            ps.setInt(1, guildId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static int countTierPlots(Connection conn, int guildId, String tier) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM land_leases WHERE guild_id=? AND tier=? AND state!='RELEASING'")) {
            ps.setInt(1, guildId);
            ps.setString(2, tier);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** 通知标记（同事务 insert-or-ignore）；首次插入才进通知列表（按日去重）。 */
    private static void markNotice(Connection conn, int guildId, String kind, String day,
                                   List<LandNotice> out) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO guild_notify(guild_id, kind, day) VALUES(?,?,?)")) {
            ps.setInt(1, guildId);
            ps.setString(2, kind);
            ps.setString(3, day);
            if (ps.executeUpdate() == 1) {
                long plotKey = -1;
                int idx = kind.indexOf(':');
                if (idx >= 0) {
                    try {
                        plotKey = Long.parseLong(kind.substring(idx + 1));
                    } catch (NumberFormatException ignored) {
                        // 非 plot 编码的 kind（未来扩展）
                    }
                }
                out.add(new LandNotice(guildId, plotKey, kind, day));
            }
        }
    }

    /** 事务内收集缓存补丁（读回最新行；null 表示行已删除），并回填公会快照。 */
    private void patchCacheInTx(Connection conn, long plotKey) throws SQLException {
        LeaseRow row = leaseRow(conn, plotKey);
        pendingPatches.put(plotKey, row == null ? null : toView(row));
        if (row != null) {
            dev.mcagora.cache.Views.GuildSnapshot snap =
                    GuildService.snapshotOf(conn, row.guildId());
            if (snap != null) pendingGuildSnaps.put(row.guildId(), snap);
        }
    }

    /** 事务后缓存补丁：COMMIT 成功后在队列线程执行。 */
    private void flushCachePatch() {
        for (Map.Entry<Long, LeaseView> e : pendingPatches.entrySet()) {
            if (e.getValue() == null) {
                byPlot.remove(e.getKey());
            } else {
                byPlot.put(e.getKey(), e.getValue());
            }
        }
        pendingPatches.clear();
        for (Map.Entry<Integer, dev.mcagora.cache.Views.GuildSnapshot> e
                : pendingGuildSnaps.entrySet()) {
            dev.mcagora.cache.Views.GuildSnapshot snap = e.getValue();
            if (snap != null) cacheGuild.accept(snap);
        }
        pendingGuildSnaps.clear();
        byGuild.clear();
        for (LeaseView v : byPlot.values()) {
            byGuild.computeIfAbsent(v.guildId(), k -> new ArrayList<>()).add(v.plotKey());
        }
    }

    /** 公会快照回填通道（构造时注入 DataCache::putGuild；无 Bukkit 依赖）。 */
    private final java.util.function.Consumer<dev.mcagora.cache.Views.GuildSnapshot> cacheGuild;

    /** 区块矩形到某点的最近水平距离（方块）。 */
    public static double chunkDistanceTo(int cx, int cz, int px, int pz) {
        int x0 = ChunkMath.minX(cx);
        int x1 = x0 + ChunkMath.CHUNK_SIZE - 1;
        int z0 = ChunkMath.minZ(cz);
        int z1 = z0 + ChunkMath.CHUNK_SIZE - 1;
        int dx = px < x0 ? x0 - px : (px > x1 ? px - x1 : 0);
        int dz = pz < z0 ? z0 - pz : (pz > z1 ? pz - z1 : 0);
        return Math.sqrt((double) dx * dx + (double) dz * dz);
    }

    // ---------- 提交包装 ----------

    private <T> CompletableFuture<Result<T>> submitLandTx(WriteQueue.DbJob<T> job) {
        return queue.submitTx(this::flushCachePatch, job);
    }
}
