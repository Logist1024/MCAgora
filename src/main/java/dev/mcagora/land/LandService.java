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
 * 领地领域服务（§5/§8.8，Phase 2）：租地 / 续租 / 自动续费开关 / 日结（补跑幂等）/ 释放。
 *
 * 一致性约定同 GuildService（§11.3）：所有变更 = 写队列单事务（权威校验+变更+审计+通知标记），
 * 内存租约缓存仅在 COMMIT 成功后由队列线程打补丁；日结依据持久化的 last_settled_day
 * 逐日补跑、重复执行幂等（§5.5 时间线，决策 D-004/D-005；now 显式传入，可测试时钟）。
 * 本类无 Bukkit 依赖；通知推送、容器清理由上层（监听器/调度器）在主线程完成。
 */
public final class LandService {

    // 通知 kind（guild_notify (guild_id, kind, day) 按日去重，kind 编码地块，决策 D-010）
    public static final String NOTIFY_EXPIRE_2 = "LAND_EXPIRE_2:";
    public static final String NOTIFY_EXPIRE_1 = "LAND_EXPIRE_1:";
    public static final String NOTIFY_GRACE = "LAND_GRACE:";
    public static final String NOTIFY_RELEASE = "LAND_RELEASE:";

    /** 结算报告：需主线程派发的通知 + 需清容器的地块（决策 D-006）。 */
    public record LandNotice(int guildId, int plotId, String kind, String day) {}
    public record SettlementReport(int leasesProcessed, List<LandNotice> notices,
                                   List<Integer> plotsToClear) {}
    /** 管理员强制释放的结果：地块编号 + 待派发的通知（释放通知与日结释放同一种类）。 */
    public record AdminRelease(int plotId, List<LandNotice> notices) {}
    public record RentResult(int plotId, String tier, int days, long paidCents,
                             String paidUntilDay) {}

    private final Database db;
    private final WriteQueue queue;
    private final Supplier<LandRules> rules;
    private final Supplier<ZoneId> zone;

    /** plotId → 租约快照；guildId → plotId 集合。仅队列线程在 COMMIT 成功后更新。 */
    private final Map<Integer, LeaseView> byPlot = new ConcurrentHashMap<>();
    private final Map<Integer, List<Integer>> byGuild = new ConcurrentHashMap<>();

    /** 待应用缓存补丁（仅队列线程访问；afterCommitPatch 中消费，§P1 缓存约定）。null=行已删除。 */
    private final java.util.LinkedHashMap<Integer, LeaseView> pendingPatches = new java.util.LinkedHashMap<>();
    /** 事务内受影响公会快照（tryPayFund 改了 fund_cents，须回填公会缓存，D-008）。 */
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
                        byPlot.put(v.plotId(), v);
                        byGuild.computeIfAbsent(v.guildId(), k -> new ArrayList<>()).add(v.plotId());
                    }
                }
            }
            return Result.success(null);
        });
    }

    // ---------- 租地（会长/干部代付，§3.4/§5.2） ----------

    public CompletableFuture<Result<RentResult>> rent(int guildId, UUID actor,
                                                      int cx, int cz, int days,
                                                      boolean premium, long now) {
        LandRules r = rules.get();
        if (days < 1 || days > r.maxPrepaidDays()) {
            return CompletableFuture.completedFuture(
                    Result.fail("land.days-invalid", 1, r.maxPrepaidDays()));
        }
        int plotId = GridMath.plotId(cx, cz);
        if (plotId < 0) {
            return CompletableFuture.completedFuture(Result.fail("land.plot-invalid"));
        }
        String tier = premium ? LeaseView.TIER_PREMIUM : LeaseView.TIER_NORMAL;
        return submitLandTx(conn -> {
            if (!officerOrAbove(conn, guildId, actor)) return Result.fail("land.no-perm");
            if (leaseRow(conn, plotId) != null) return Result.fail("land.plot-taken");
            int count = countTierPlots(conn, guildId, tier);
            int limit = premium ? r.maxPremiumPerGuild() : r.maxNormalPerGuild();
            if (count >= limit) {
                return Result.fail(premium ? "land.limit-premium" : "land.limit-normal", limit);
            }
            long cost = (long) days * r.rentCents(tier);
            if (!GuildService.tryPayFund(conn, guildId, cost, now, Ids.fmt(actor),
                    AuditLog.LAND_RENT, "plot=" + plotId + " days=" + days + " tier=" + tier)) {
                return Result.fail("land.fund-insufficient", Money.format(cost));
            }
            String today = DayKey.of(now, zone.get());
            String paidUntil = DayKey.plusDays(today, days - 1);
            insertLease(conn, plotId, cx, cz, guildId, tier, r.autoRenewDefault(),
                    paidUntil, today, now);
            // 扣费审计已由 tryPayFund 写入（LAND_RENT，target=guild:id，detail 含 plot/days/tier）
            patchCacheInTx(conn, plotId);
            return Result.success(new RentResult(plotId, tier, days, cost, paidUntil));
        });
    }

    // ---------- 手动续租（ACTIVE 内顺延 / GRACE 恢复，决策 D-004/D-005） ----------

    public CompletableFuture<Result<RentResult>> renew(int guildId, UUID actor, int plotId,
                                                       int days, long now) {
        LandRules r = rules.get();
        if (days < 1 || days > r.maxPrepaidDays()) {
            return CompletableFuture.completedFuture(
                    Result.fail("land.days-invalid", 1, r.maxPrepaidDays()));
        }
        return submitLandTx(conn -> {
            if (!officerOrAbove(conn, guildId, actor)) return Result.fail("land.no-perm");
            LeaseRow lease = leaseRow(conn, plotId);
            if (lease == null) return Result.fail("land.plot-free");
            if (lease.guildId != guildId) return Result.fail("land.not-owner");
            if (LeaseView.RELEASING.equals(lease.state)) return Result.fail("land.releasing");
            String today = DayKey.of(now, zone.get());
            String newPaid;
            boolean fromGrace = LeaseView.GRACE.equals(lease.state)
                    || DayKey.diffDays(today, lease.paidUntilDay) > 0;
            if (fromGrace) {
                // 宽限恢复：从今天起重新预付，状态回 ACTIVE
                newPaid = DayKey.plusDays(today, days - 1);
            } else {
                // 预付期内顺延：总预付窗口 ≤ maxPrepaidDays（决策 D-005）
                newPaid = DayKey.plusDays(lease.paidUntilDay, days);
                if (DayKey.diffDays(newPaid, today) + 1 > r.maxPrepaidDays()) {
                    return Result.fail("land.prepaid-cap", r.maxPrepaidDays());
                }
            }
            long cost = (long) days * r.rentCents(lease.tier);
            if (!GuildService.tryPayFund(conn, guildId, cost, now, Ids.fmt(actor),
                    AuditLog.LAND_RENEW_MANUAL, "plot=" + plotId + " days=" + days
                            + " paid_until=" + newPaid)) {
                return Result.fail("land.fund-insufficient", Money.format(cost));
            }
            updateLease(conn, plotId, lease.tier, lease.autoRenew, newPaid, null,
                    LeaseView.ACTIVE, lease.lastSettledDay, now);
            // 扣费审计已由 tryPayFund 写入（LAND_RENEW_MANUAL）
            patchCacheInTx(conn, plotId);
            return Result.success(new RentResult(plotId, lease.tier, days, cost, newPaid));
        });
    }

    // ---------- 自动续费开关（会长/干部，§8.8） ----------

    public CompletableFuture<Result<Boolean>> setAuto(int guildId, UUID actor, int plotId,
                                                      boolean on, long now) {
        return submitLandTx(conn -> {
            if (!officerOrAbove(conn, guildId, actor)) return Result.fail("land.no-perm");
            LeaseRow lease = leaseRow(conn, plotId);
            if (lease == null) return Result.fail("land.plot-free");
            if (lease.guildId != guildId) return Result.fail("land.not-owner");
            updateLease(conn, plotId, lease.tier, on ? 1 : 0, lease.paidUntilDay,
                    lease.graceUntilDay, lease.state, lease.lastSettledDay, now);
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.LAND_AUTO_SET, null,
                    "plot:" + plotId, "auto_renew=" + on);
            patchCacheInTx(conn, plotId);
            return Result.success(on);
        });
    }

    // ---------- 日结（§5.5 时间线；依据 last_settled_day 逐日补跑，幂等） ----------

    /**
     * 结算至 today（now 所在日）。对每条租约从 last_settled_day+1 逐日推进：
     * 到期提醒（D-2/D-1）→ 预付期满自动扣费（成功滚动/失败进宽限）→ 宽限逐日重试 →
     * 宽限满释放（RELEASING，容器清理由上层完成后 completeRelease 删行）。
     * 重复调用幂等；停机错过的每一天按顺序补跑（§5.5）。
     * 公会已解散的租约立即释放（决策 D-007 兜底层之一）。
     */
    public CompletableFuture<SettlementReport> settleAll(long now) {
        List<LandNotice> notices = new ArrayList<>();
        List<Integer> clear = new ArrayList<>();
        int[] processed = new int[1];
        return submitLandTx(conn -> {
            String today = DayKey.of(now, zone.get());
            LandRules r = rules.get();
            List<LeaseRow> rows = allLeases(conn);
            for (LeaseRow lease : rows) {
                if (LeaseView.RELEASING.equals(lease.state)) continue;
                // 公会已解散 → 立即释放（不受结算锚点限制，决策 D-007 兜底层之一）
                if (!guildActive(conn, lease.guildId)) {
                    processed[0]++;
                    releaseWithinTx(conn, lease, today, now, notices, clear);
                    patchCacheInTx(conn, lease.plotId);
                    continue;
                }
                if (DayKey.diffDays(today, lease.lastSettledDay) <= 0) continue;
                processed[0]++;
                settleLease(conn, lease, today, r, now, notices, clear);
            }
            // notices/clear 以不可变副本随结果带出（队列线程内顺序执行，安全）
            Result<SettlementReport> out = Result.success(new SettlementReport(
                    processed[0], List.copyOf(notices), List.copyOf(clear)));
            notices.clear();
            clear.clear();
            return out;
        }).thenApply(rr -> rr.ok ? rr.value
                : new SettlementReport(0, List.of(), List.of()));
    }

    /** 单条租约逐日推进（事务内；行字段以局部变量推进，末尾一次性 UPDATE + 缓存补丁）。 */
    private void settleLease(Connection conn, LeaseRow lease, String today, LandRules r,
                             long now, List<LandNotice> notices, List<Integer> plotsToClear)
            throws SQLException {
        String state = lease.state;
        String paidUntil = lease.paidUntilDay;
        String graceUntil = lease.graceUntilDay;
        boolean auto = lease.autoRenew == 1;
        long rent = r.rentCents(lease.tier);
        boolean released = false;

        // 公会已解散 → 立即释放（决策 D-007）
        if (!guildActive(conn, lease.guildId)) {
            releaseWithinTx(conn, lease, DayKey.plusDays(lease.lastSettledDay, 1),
                    now, notices, plotsToClear);
            patchCacheInTx(conn, lease.plotId);
            return;
        }

        String lastSettled = lease.lastSettledDay;
        while (DayKey.diffDays(today, lastSettled) > 0) {
            String d = DayKey.plusDays(lastSettled, 1);
            switch (state) {
                case LeaseView.ACTIVE -> {
                    int gap = DayKey.diffDays(paidUntil, d); // >0 = 距到期还有 gap 天
                    if (gap == 2) {
                        markNotice(conn, lease.guildId, NOTIFY_EXPIRE_2 + lease.plotId, d, notices);
                    } else if (gap == 1) {
                        markNotice(conn, lease.guildId, NOTIFY_EXPIRE_1 + lease.plotId, d, notices);
                    }
                    if (DayKey.diffDays(d, paidUntil) > 0) { // 预付期满（d > paid_until）
                        if (auto) {
                            if (GuildService.tryPayFund(conn, lease.guildId, rent, now, "server",
                                    AuditLog.LAND_RENEW_AUTO,
                                    "plot=" + lease.plotId + " day=" + d)) {
                                paidUntil = d; // 滚动续 1 天，保持 ACTIVE（§5.5）
                            } else {
                                AuditLog.write(conn, now, "server",
                                        AuditLog.LAND_RENEW_AUTO_FAIL, rent,
                                        "plot:" + lease.plotId, "day=" + d + " enter_grace");
                                state = LeaseView.GRACE;
                                graceUntil = DayKey.plusDays(paidUntil, r.graceDays());
                                AuditLog.write(conn, now, "server", AuditLog.LAND_GRACE_ENTER,
                                        null, "plot:" + lease.plotId, "grace_until=" + graceUntil);
                                markNotice(conn, lease.guildId, NOTIFY_GRACE + lease.plotId,
                                        d, notices);
                            }
                        } else {
                            // 手动模式届满未续同样进宽限期（决策 D-004）
                            state = LeaseView.GRACE;
                            graceUntil = DayKey.plusDays(paidUntil, r.graceDays());
                            AuditLog.write(conn, now, "server", AuditLog.LAND_GRACE_ENTER,
                                    null, "plot:" + lease.plotId, "grace_until=" + graceUntil);
                            markNotice(conn, lease.guildId, NOTIFY_GRACE + lease.plotId,
                                    d, notices);
                        }
                    }
                }
                case LeaseView.GRACE -> {
                    if (DayKey.diffDays(d, graceUntil) > 0) { // d > grace_until → 宽限期满释放
                        releaseWithinTx(conn, lease, d, now, notices, plotsToClear);
                        patchCacheInTx(conn, lease.plotId);
                        return;
                    } else if (auto) {
                        // 宽限期内每日 00:00 重试，任一日成功立即恢复（§5.5）
                        if (GuildService.tryPayFund(conn, lease.guildId, rent, now, "server",
                                AuditLog.LAND_RENEW_AUTO,
                                "plot=" + lease.plotId + " day=" + d + " retry")) {
                            paidUntil = d;
                            state = LeaseView.ACTIVE;
                            graceUntil = null;
                        } else {
                            AuditLog.write(conn, now, "server", AuditLog.LAND_RENEW_AUTO_FAIL,
                                    rent, "plot:" + lease.plotId, "day=" + d + " retry_fail");
                        }
                    }
                }
                default -> { /* RELEASING：不参与日结 */ }
            }
            lastSettled = d;
        }

        updateLease(conn, lease.plotId, lease.tier, auto ? 1 : 0, paidUntil, graceUntil,
                state, lastSettled, now);
        patchCacheInTx(conn, lease.plotId);
    }

    /** 释放标记（事务内）：置 RELEASING + 审计 + 通知；地块待上层清容器后 completeRelease 删行。 */
    private void releaseWithinTx(Connection conn, LeaseRow lease, String day, long now,
                                 List<LandNotice> notices, List<Integer> plotsToClear)
            throws SQLException {
        updateLease(conn, lease.plotId, lease.tier, lease.autoRenew, lease.paidUntilDay,
                lease.graceUntilDay, LeaseView.RELEASING, lease.lastSettledDay, now);
        AuditLog.write(conn, now, "server", AuditLog.LAND_RELEASE, null,
                "plot:" + lease.plotId, "guild=" + lease.guildId + " tier=" + lease.tier);
        markNotice(conn, lease.guildId, NOTIFY_RELEASE + lease.plotId, day, notices);
        plotsToClear.add(lease.plotId);
    }

    // ---------- 解散收回 / 启动对账 / 释放完成（决策 D-006/D-007） ----------

    /** 公会解散后收回名下全部地块：置 RELEASING，返回待清容器地块。 */
    public CompletableFuture<List<Integer>> releaseByGuild(int guildId, String actor, long now) {
        return submitLandTx(conn -> {
            List<Integer> plots = new ArrayList<>();
            List<LandNotice> notices = new ArrayList<>();
            for (LeaseRow lease : allLeases(conn)) {
                if (lease.guildId != guildId) continue;
                if (LeaseView.RELEASING.equals(lease.state)) {
                    plots.add(lease.plotId);
                    continue;
                }
                releaseWithinTx(conn, lease, DayKey.of(now, zone.get()), now, notices, plots);
                AuditLog.write(conn, now, actor, AuditLog.LAND_RELEASE, null,
                        "plot:" + lease.plotId, "reason=guild_dissolved guild=" + guildId);
                patchCacheInTx(conn, lease.plotId);
            }
            return Result.success(plots);
        }).thenApply(r -> r.ok ? r.value : List.<Integer>of());
    }

    /**
     * 启动对账：① 所有 RELEASING 中间态（崩溃窗口）重新进入"待清容器"流程；
     * ② 所属公会已解散/不存在的租约补释放。返回待主线程清容器的地块。
     */
    public CompletableFuture<List<Integer>> reconcileOnBoot(long now) {
        return submitLandTx(conn -> {
            List<Integer> plots = new ArrayList<>();
            List<LandNotice> notices = new ArrayList<>();
            for (LeaseRow lease : allLeases(conn)) {
                if (LeaseView.RELEASING.equals(lease.state)) {
                    plots.add(lease.plotId);
                    continue;
                }
                if (!guildActive(conn, lease.guildId)) {
                    releaseWithinTx(conn, lease, DayKey.of(now, zone.get()), now, notices, plots);
                    patchCacheInTx(conn, lease.plotId);
                }
            }
            return Result.success(plots);
        }).thenApply(r -> r.ok ? r.value : List.<Integer>of());
    }

    /**
     * 管理员强制释放单个地块（§3.10 扩展）：置 RELEASING，待上层清容器后 completeRelease。
     * 释放通知随结果返回，由命令层派发给公会成员——与日结触发的释放同一文案（原先通知生成后被丢弃，成员无感知，D-033）。
     */
    public CompletableFuture<Result<AdminRelease>> releaseByAdmin(int plotId, String actor, long now) {
        return submitLandTx(conn -> {
            LeaseRow lease = leaseRow(conn, plotId);
            if (lease == null) return Result.fail("land.plot-free");
            if (LeaseView.RELEASING.equals(lease.state)) return Result.fail("land.releasing");
            List<LandNotice> notices = new ArrayList<>();
            List<Integer> plots = new ArrayList<>();
            releaseWithinTx(conn, lease, DayKey.of(now, zone.get()), now, notices, plots);
            AuditLog.write(conn, now, actor, AuditLog.GADMIN_LAND_RELEASE, null,
                    "plot:" + plotId, "guild=" + lease.guildId + " tier=" + lease.tier);
            patchCacheInTx(conn, plotId);
            return Result.success(new AdminRelease(plotId, List.copyOf(notices)));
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

    /** 容器清理完成后删除租约行（地块回自由池）；幂等（行不在则无操作）。 */
    public CompletableFuture<Result<Integer>> completeRelease(int plotId, long now) {
        return submitLandTx(conn -> {
            int n;
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM land_leases WHERE plot_id=? AND state='RELEASING'")) {
                ps.setInt(1, plotId);
                n = ps.executeUpdate();
            }
            if (n == 1) {
                AuditLog.write(conn, now, "server", AuditLog.LAND_RELEASE_DONE, null,
                        "plot:" + plotId, "containers_cleared");
            }
            patchCacheInTx(conn, plotId);
            return Result.success(plotId);
        });
    }

    // ---------- 查询（读缓存，主线程安全） ----------

    public LeaseView lease(int plotId) {
        return byPlot.get(plotId);
    }

    public List<LeaseView> leasesOfGuild(int guildId) {
        List<Integer> plots = byGuild.get(guildId);
        if (plots == null) return List.of();
        List<LeaseView> out = new ArrayList<>();
        for (int p : plots) {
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

    private record LeaseRow(int plotId, int cx, int cz, int guildId, String tier, int autoRenew,
                            String paidUntilDay, String graceUntilDay, String state,
                            String lastSettledDay, long rentedAt) {}

    private static final String LEASE_COLS =
            "plot_id, cx, cz, guild_id, tier, auto_renew, paid_until_day, grace_until_day, "
                    + "state, last_settled_day, rented_at";

    private static LeaseRow readLease(ResultSet rs) throws SQLException {
        return new LeaseRow(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4),
                rs.getString(5), rs.getInt(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getLong(11));
    }

    private static LeaseView toView(LeaseRow row) {
        return new LeaseView(row.plotId, row.cx, row.cz, row.guildId, row.tier,
                row.autoRenew == 1, row.paidUntilDay, row.graceUntilDay, row.state,
                row.lastSettledDay, row.rentedAt);
    }

    private static LeaseRow leaseRow(Connection conn, int plotId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT " + LEASE_COLS + " FROM land_leases WHERE plot_id=?")) {
            ps.setInt(1, plotId);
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

    private static void insertLease(Connection conn, int plotId, int cx, int cz, int guildId,
                                    String tier, boolean autoRenew, String paidUntil,
                                    String today, long now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO land_leases(plot_id, cx, cz, guild_id, tier, auto_renew, "
                        + "paid_until_day, grace_until_day, state, last_settled_day, rented_at, "
                        + "updated_at) VALUES(?,?,?,?,?,?,?,NULL,'ACTIVE',?,?,?)")) {
            ps.setInt(1, plotId);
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

    private static void updateLease(Connection conn, int plotId, String tier, int autoRenew,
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
            ps.setInt(8, plotId);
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

    /** 通知标记（同事务 insert-or-ignore）；首次插入才进通知列表（按日去重，决策 D-010）。 */
    private static void markNotice(Connection conn, int guildId, String kind, String day,
                                   List<LandNotice> out) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO guild_notify(guild_id, kind, day) VALUES(?,?,?)")) {
            ps.setInt(1, guildId);
            ps.setString(2, kind);
            ps.setString(3, day);
            if (ps.executeUpdate() == 1) {
                int plotId = -1;
                int idx = kind.indexOf(':');
                if (idx >= 0) {
                    try {
                        plotId = Integer.parseInt(kind.substring(idx + 1));
                    } catch (NumberFormatException ignored) {
                        // 非 plot 编码的 kind（未来扩展）
                    }
                }
                out.add(new LandNotice(guildId, plotId, kind, day));
            }
        }
    }

    /** 事务内收集缓存补丁（读回最新行；null 表示行已删除，提交后从缓存移除）；
     *  同时回填该租约公会快照（资金池可能已扣减）。 */
    private void patchCacheInTx(Connection conn, int plotId) throws SQLException {
        LeaseRow row = leaseRow(conn, plotId);
        pendingPatches.put(plotId, row == null ? null : toView(row));
        if (row != null) {
            dev.mcagora.cache.Views.GuildSnapshot snap =
                    GuildService.snapshotOf(conn, row.guildId());
            if (snap != null) pendingGuildSnaps.put(row.guildId(), snap);
        }
    }

    /** 事务后缓存补丁：COMMIT 成功后在队列线程执行（WriteQueue.submitTx 保证次序）。 */
    private void flushCachePatch() {
        for (Map.Entry<Integer, LeaseView> e : pendingPatches.entrySet()) {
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
        // 重建 guild 索引（租约规模 ≤ 数千，重建成本可忽略）
        byGuild.clear();
        for (LeaseView v : byPlot.values()) {
            byGuild.computeIfAbsent(v.guildId(), k -> new ArrayList<>()).add(v.plotId());
        }
    }

    /** 公会快照回填通道（构造时注入 DataCache::putGuild；无 Bukkit 依赖）。 */
    private final java.util.function.Consumer<dev.mcagora.cache.Views.GuildSnapshot> cacheGuild;

    // ---------- 提交包装 ----------

    /** 事务模板：COMMIT 成功后应用本服务缓存补丁（缓存只在落库后更新，§11.3/P1 约定）。 */
    private <T> CompletableFuture<Result<T>> submitLandTx(WriteQueue.DbJob<T> job) {
        return queue.submitTx(this::flushCachePatch, job);
    }
}
