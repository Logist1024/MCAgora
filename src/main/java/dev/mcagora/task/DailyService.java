package dev.mcagora.task;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.market.MarketRules;
import dev.mcagora.util.DayKey;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 签到与在线奖励（§8.6）：
 * - 签到 20.00，连续第 7 天（14/21 同理）100.00，中断则连签计数归 1；
 * - 在线每 30 分钟 10.00，每日上限 80.00；在线时长每分钟落库（重启不丢）。
 * 全部以持久化 player_daily(uuid, day) 判定，now 显式传入（可测试时钟）。
 */
public final class DailyService {

    public record DailyView(String day, long streak, boolean checkedIn,
                            int onlineSeconds, int onlineRewardPaid) {}

    public record CheckinResult(long rewardCents, long streak) {}

    private final Database db;
    private final WriteQueue queue;
    private final Supplier<MarketRules> rules;
    private final Supplier<ZoneId> zone;
    private final DataCache cache;

    public DailyService(Database db, WriteQueue queue, Supplier<MarketRules> rules,
                        Supplier<ZoneId> zone, DataCache cache) {
        this.db = db;
        this.queue = queue;
        this.rules = rules;
        this.zone = zone;
        this.cache = cache;
    }

    // ---------- 事务内静态工具 ----------

    /** 确保当日行存在。 */
    public static void ensureDailyRow(Connection c, UUID uuid, String today) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT OR IGNORE INTO player_daily(uuid, day) VALUES(?,?)")) {
            ps.setString(1, Ids.fmt(uuid));
            ps.setString(2, today);
            ps.executeUpdate();
        }
    }

    /** 签到（§8.6）：中断归 1、第 7 天 100；重复签到拒绝。 */
    public static CheckinResult checkinWithinTx(Connection c, UUID uuid, long now,
                                                MarketRules r, ZoneId zone) throws SQLException {
        String today = DayKey.of(now, zone);
        ensureDailyRow(c, uuid, today);
        long streak;
        long reward;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT checkin_at, checkin_streak FROM player_daily WHERE uuid=? AND day=?")) {
            ps.setString(1, Ids.fmt(uuid));
            ps.setString(2, today);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getLong(1) != 0) return null; // 已签到
                String yesterday = DayKey.plusDays(today, -1);
                long yStreak = streakOf(c, uuid, yesterday);
                streak = yStreak > 0 ? yStreak + 1 : 1;
                reward = (streak % r.checkinStreakDays() == 0)
                        ? r.checkinStreakCents() : r.checkinCents();
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE player_daily SET checkin_at=?, checkin_streak=? WHERE uuid=? AND day=?")) {
            ps.setLong(1, now);
            ps.setLong(2, streak);
            ps.setString(3, Ids.fmt(uuid));
            ps.setString(4, today);
            ps.executeUpdate();
        }
        Ledger.addBalance(c, uuid, reward);
        AuditLog.write(c, now, Ids.fmt(uuid), AuditLog.CHECKIN, reward, Ids.fmt(uuid),
                "streak=" + streak);
        return new CheckinResult(reward, streak);
    }

    private static long streakOf(Connection c, UUID uuid, String day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT checkin_streak FROM player_daily WHERE uuid=? AND day=?")) {
            ps.setString(1, Ids.fmt(uuid));
            ps.setString(2, day);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    /** 在线时长落库 + 按区间发放在线奖励（每 intervalSeconds 发一次，每日上限）。 */
    public static void onlineTickWithinTx(Connection c, List<UUID> online, int seconds, long now,
                                          MarketRules r, ZoneId zone) throws SQLException {
        String today = DayKey.of(now, zone);
        for (UUID uuid : online) {
            ensureDailyRow(c, uuid, today);
            int perRewardSeconds = r.onlineIntervalSeconds();
            int capRewards = (int) (r.onlineDailyCapCents() / r.onlineRewardCents());
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE player_daily SET online_seconds = online_seconds + ? "
                            + "WHERE uuid=? AND day=?")) {
                ps.setInt(1, seconds);
                ps.setString(2, Ids.fmt(uuid));
                ps.setString(3, today);
                ps.executeUpdate();
            }
            long totalSeconds;
            int paid;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT online_seconds, online_reward_paid FROM player_daily "
                            + "WHERE uuid=? AND day=?")) {
                ps.setString(1, Ids.fmt(uuid));
                ps.setString(2, today);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    totalSeconds = rs.getLong(1);
                    paid = rs.getInt(2);
                }
            }
            int due = (int) Math.min(capRewards - paid, totalSeconds / perRewardSeconds - paid);
            if (due > 0) {
                long amount = due * r.onlineRewardCents();
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE player_daily SET online_reward_paid = online_reward_paid + ? "
                                + "WHERE uuid=? AND day=?")) {
                    ps.setInt(1, due);
                    ps.setString(2, Ids.fmt(uuid));
                    ps.setString(3, today);
                    ps.executeUpdate();
                }
                Ledger.addBalance(c, uuid, amount);
                AuditLog.write(c, now, "server", AuditLog.ONLINE_REWARD, amount,
                        Ids.fmt(uuid), "rewards=" + due + " seconds=" + totalSeconds);
            }
        }
    }

    // ---------- 队列操作 ----------

    /** 签到命令入口。 */
    public CompletableFuture<Result<CheckinResult>> checkin(UUID uuid, long now) {
        long[] balance = new long[1];
        return queue.submitTx(conn -> {
            CheckinResult res = checkinWithinTx(conn, uuid, now, rules.get(), zone.get());
            if (res == null) return Result.fail("daily.already-checked");
            balance[0] = Ledger.balanceOf(conn, uuid);
            return Result.success(res);
        }).thenApply(r -> {
            if (r.ok) bumpBalanceCache(uuid, balance[0]);
            return r;
        });
    }

    /** 在线时长批量落库（每分钟调度；在线玩家列表由主线程传入）。 */
    public CompletableFuture<Result<Void>> onlineTick(List<UUID> online, int seconds, long now) {
        Map<UUID, Long> balances = new ConcurrentHashMap<>();
        return queue.<Void>submitTx(conn -> {
            onlineTickWithinTx(conn, online, seconds, now, rules.get(), zone.get());
            for (UUID u : online) {
                if (cache.account(u) != null) balances.put(u, Ledger.balanceOf(conn, u));
            }
            return Result.success(null);
        }).thenApply(r -> {
            if (r.ok) {
                balances.forEach(this::bumpBalanceCache);
            }
            return r;
        });
    }

    /** 当日签到/在线状态。 */
    public CompletableFuture<DailyView> viewOf(UUID uuid, long now) {
        return queue.submit(conn -> {
            String today = DayKey.of(now, zone.get());
            ensureDailyRow(conn, uuid, today);
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT day, checkin_streak, checkin_at, online_seconds, online_reward_paid "
                            + "FROM player_daily WHERE uuid=? AND day=?")) {
                ps.setString(1, Ids.fmt(uuid));
                ps.setString(2, today);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return Result.success(new DailyView(rs.getString(1), rs.getLong(2),
                            rs.getLong(3) != 0, rs.getInt(4), rs.getInt(5)));
                }
            }
        }).thenApply(r -> r.ok ? r.value
                : new DailyView("", 0, false, 0, 0));
    }

    // ---------- 缓存补丁 ----------

    private void bumpBalanceCache(UUID uuid, long balance) {
        AccountView acc = cache.account(uuid);
        if (acc == null) return;
        cache.putAccount(new AccountView(uuid, acc.name(), balance, acc.lastSeen()));
    }

    /** 显示用：金额格式化。 */
    public static String fmt(long cents) {
        return Money.format(cents);
    }
}
