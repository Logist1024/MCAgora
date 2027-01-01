package dev.mcagora.task;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.market.MarketRules;
import dev.mcagora.util.DayKey;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 每日任务（§4.5/§8.6）：每人每天 3 个随机任务（采集/击杀/交易），0 点（生态时区）
 * 以持久化日期键刷新；跨天与离线多天天然正确（首次触达当天即生成新行）。
 * 交易类仅统计拍卖行成交（MarketService 回调），同一对手方当日只计一次（trade_partners 表），
 * 创造模式由监听层拦截不计。奖励直接入余额并审计；全完成额外 +50（同事务一次）。
 */
public final class TaskService {

    public static final String TYPE_GATHER = "GATHER";
    public static final String TYPE_KILL = "KILL";
    public static final String TYPE_TRADE = "TRADE";

    public record TaskView(int slot, String type, int target, int progress,
                           long rewardCents, boolean completed) {}

    /** 一次进度推进里"刚刚完成"的任务（供上层发聊天提示，D-034）。 */
    public record TaskDone(String type, int target, long rewardCents) {}

    /** 本次推进的结果：刚完成的任务 + 本次发放的全完成加成（0 = 未发）。 */
    public record ProgressOutcome(List<TaskDone> tasks, long bonusCents) {

        public static final ProgressOutcome NONE = new ProgressOutcome(List.of(), 0);

        public boolean nothing() {
            return tasks.isEmpty() && bonusCents <= 0;
        }
    }

    /** 交易类进度推进结果：买家、卖家各一份。 */
    public record TradeOutcome(ProgressOutcome buyer, ProgressOutcome seller) {

        public static final TradeOutcome NONE = new TradeOutcome(ProgressOutcome.NONE, ProgressOutcome.NONE);
    }

    /** 进度落库的结果：最新余额 + 本次刚完成的任务。 */
    public record FlushOutcome(long balanceCents, ProgressOutcome done) {}

    private final Database db;
    private final WriteQueue queue;
    private final Supplier<MarketRules> rules;
    private final Supplier<ZoneId> zone;
    private final dev.mcagora.cache.DataCache cache;

    public TaskService(Database db, WriteQueue queue, Supplier<MarketRules> rules,
                       Supplier<ZoneId> zone, dev.mcagora.cache.DataCache cache) {
        this.db = db;
        this.queue = queue;
        this.rules = rules;
        this.zone = zone;
        this.cache = cache;
    }

    // ---------- 事务内静态工具（供监听器 flush / MarketService 成交回调复用） ----------

    /** 确保当天 3 个任务存在（首次触达生成；随机按 uuid+day 种子，可复现）。 */
    public static void ensureToday(Connection c, UUID uuid, String today, long now,
                                   MarketRules r) throws SQLException {
        int count = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT COUNT(*) FROM player_tasks WHERE uuid=? AND day=?")) {
            ps.setString(1, Ids.fmt(uuid));
            ps.setString(2, today);
            try (ResultSet rs = ps.executeQuery()) {
                count = rs.next() ? rs.getInt(1) : 0;
            }
        }
        if (count > 0) return;
        java.util.Random random = new java.util.Random(
                Ids.fmt(uuid).hashCode() * 31 + today.hashCode());
        // 三个槽位不重复抽型（采集/击杀/交易各一，§4.5 类型示例）；奖励/目标跟随类型而非槽位
        List<String> types = new ArrayList<>(List.of(TYPE_GATHER, TYPE_KILL, TYPE_TRADE));
        java.util.Collections.shuffle(types, random);
        for (int slot = 0; slot < 3; slot++) {
            String type = types.get(slot);
            long reward = switch (type) {
                case TYPE_GATHER -> r.rewardGatherCents();
                case TYPE_KILL -> r.rewardKillCents();
                default -> r.rewardTradeCents();
            };
            int target = switch (type) {
                case TYPE_GATHER -> r.gatherTarget();
                case TYPE_KILL -> r.killTarget();
                default -> r.tradeTarget();
            };
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO player_tasks(uuid, day, slot, type, target, progress, reward_cents) "
                            + "VALUES(?,?,?,?,?,0,?)")) {
                ps.setString(1, Ids.fmt(uuid));
                ps.setString(2, today);
                ps.setInt(3, slot);
                ps.setString(4, type);
                ps.setInt(5, target);
                ps.setLong(6, reward);
                ps.executeUpdate();
            }
        }
    }

    /** 通用进度推进（采集/击杀/交易）：完成即发奖；三格全完成发全勤加成（各一次）。
     *  行先整体读出再逐条处理（避免开放 ResultSet 上的嵌套查询）。
     *  @return 本次刚完成的任务与本次发放的加成（供上层发聊天提示）。 */
    public static ProgressOutcome progress(Connection c, UUID uuid, String type, int delta, long now,
                                           MarketRules r, ZoneId zone) throws SQLException {
        String today = DayKey.of(now, zone);
        ensureToday(c, uuid, today, now, r);
        record Row(int slot, String rowType, int target, int progress, long reward, boolean done) {}
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT slot, type, target, progress, reward_cents, completed_at FROM player_tasks "
                        + "WHERE uuid=? AND day=? ORDER BY slot")) {
            ps.setString(1, Ids.fmt(uuid));
            ps.setString(2, today);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new Row(rs.getInt(1), rs.getString(2), rs.getInt(3), rs.getInt(4),
                            rs.getLong(5), rs.getLong(6) != 0));
                }
            }
        }
        int totalCompleted = 0;
        List<TaskDone> done = new ArrayList<>();
        for (Row row : rows) {
            if (row.done()) {
                totalCompleted++;
                continue;
            }
            if (!row.rowType().equals(type)) continue;
            int newProgress = (int) Math.min(row.target(), (long) row.progress() + delta);
            if (newProgress >= row.target()) {
                try (PreparedStatement up = c.prepareStatement(
                        "UPDATE player_tasks SET progress=?, completed_at=? "
                                + "WHERE uuid=? AND day=? AND slot=?")) {
                    up.setInt(1, newProgress);
                    up.setLong(2, now);
                    up.setString(3, Ids.fmt(uuid));
                    up.setString(4, today);
                    up.setInt(5, row.slot());
                    up.executeUpdate();
                }
                if (row.reward() > 0) Ledger.addBalance(c, uuid, row.reward());
                AuditLog.write(c, now, "server", AuditLog.TASK_REWARD, row.reward(),
                        Ids.fmt(uuid), row.rowType() + " target=" + row.target());
                done.add(new TaskDone(row.rowType(), row.target(), row.reward()));
                totalCompleted++;
            } else {
                try (PreparedStatement up = c.prepareStatement(
                        "UPDATE player_tasks SET progress=? WHERE uuid=? AND day=? AND slot=?")) {
                    up.setInt(1, newProgress);
                    up.setString(2, Ids.fmt(uuid));
                    up.setString(3, today);
                    up.setInt(4, row.slot());
                    up.executeUpdate();
                }
            }
        }
        // 全完成额外奖励（§4.5：+50；只发一次）
        long bonusPaid = 0;
        if (rows.size() == 3 && totalCompleted == 3) {
            boolean paid;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT all_bonus_paid FROM player_daily WHERE uuid=? AND day=?")) {
                ps.setString(1, Ids.fmt(uuid));
                ps.setString(2, today);
                try (ResultSet rs = ps.executeQuery()) {
                    paid = rs.next() && rs.getInt(1) == 1;
                }
            }
            if (!paid) {
                DailyService.ensureDailyRow(c, uuid, today);
                try (PreparedStatement up = c.prepareStatement(
                        "UPDATE player_daily SET all_bonus_paid=1 WHERE uuid=? AND day=?")) {
                    up.setString(1, Ids.fmt(uuid));
                    up.setString(2, today);
                    up.executeUpdate();
                }
                if (r.bonusAllCents() > 0) Ledger.addBalance(c, uuid, r.bonusAllCents());
                AuditLog.write(c, now, "server", AuditLog.TASK_BONUS, r.bonusAllCents(),
                        Ids.fmt(uuid), "all_tasks_done");
                bonusPaid = r.bonusAllCents();
            }
        }
        // 余额缓存补丁由上层 flush（本方法在事务内，无缓存访问）
        return done.isEmpty() && bonusPaid <= 0
                ? ProgressOutcome.NONE : new ProgressOutcome(List.copyOf(done), bonusPaid);
    }


    /** 交易进度（MarketService 成交回调）：对手方当日只计一次；自成交不计。 */
    public static TradeOutcome progressTrade(Connection c, UUID buyer, UUID seller, long now,
                                             MarketRules r, ZoneId zone) throws SQLException {
        if (buyer.equals(seller)) return TradeOutcome.NONE;
        String today = DayKey.of(now, zone);
        ProgressOutcome buyerSide = ProgressOutcome.NONE;
        ProgressOutcome sellerSide = ProgressOutcome.NONE;
        boolean firstBuyerSide = markPartner(c, buyer, seller, today);
        if (firstBuyerSide) {
            buyerSide = progress(c, buyer, TYPE_TRADE, 1, now, r, zone);
        }
        boolean firstSellerSide = markPartner(c, seller, buyer, today);
        if (firstSellerSide) {
            sellerSide = progress(c, seller, TYPE_TRADE, 1, now, r, zone);
        }
        return new TradeOutcome(buyerSide, sellerSide);
    }

    /** @return true = 该对手方当日首次记录。 */
    private static boolean markPartner(Connection c, UUID uuid, UUID partner, String day)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT OR IGNORE INTO trade_partners(uuid, day, partner) VALUES(?,?,?)")) {
            ps.setString(1, Ids.fmt(uuid));
            ps.setString(2, day);
            ps.setString(3, Ids.fmt(partner));
            return ps.executeUpdate() == 1;
        }
    }

    // ---------- 队列操作 ----------

    /** 采集/击杀缓冲 flush：批量推进并回填余额缓存；结果里带回本次刚完成的任务（供聊天提示）。 */
    public CompletableFuture<Result<FlushOutcome>> flushProgress(UUID uuid, String type, int delta,
                                                                 long now) {
        long[] balance = new long[1];
        return queue.submitTx(() -> bumpBalance(uuid, balance[0]), conn -> {
            ProgressOutcome done = progress(conn, uuid, type, delta, now, rules.get(), zone.get());
            balance[0] = Ledger.balanceOf(conn, uuid);
            return Result.success(new FlushOutcome(balance[0], done));
        });
    }

    // ---------- 界面/提示文案（纯函数；数值跟随配置，D-035） ----------

    /** 任务描述：界面与聊天提示共用。 */
    public static String taskLabel(String type, int target) {
        return switch (type) {
            case TYPE_GATHER -> "采集 " + target + " 个方块";
            case TYPE_KILL -> "击杀 " + target + " 只怪物";
            default -> "完成 " + target + " 笔市场交易";
        };
    }

    /** 在线奖励一行（intervalSeconds 为配置的间隔秒数）。 */
    public static String onlineRewardLabel(long rewardCents, int intervalSeconds, long dailyCapCents) {
        return "&7在线奖励 &e" + Money.format(rewardCents) + " 金币/" + (intervalSeconds / 60)
                + " 分钟 &7（日上限 " + Money.format(dailyCapCents) + "）";
    }

    /** 全部完成加成一行。 */
    public static String allDoneLabel(long bonusCents) {
        return "&a全部完成！已获 &e+" + Money.format(bonusCents) + " &a加成";
    }

    /** 签到按钮一行。 */
    public static String checkinLabel(int streakDays, long streakCents) {
        return "&e每日签到 &7（连签第 " + streakDays + " 天 " + Money.format(streakCents) + " 金币）";
    }

    /** 当天任务列表（ensureToday 语义：读前先补生成）。 */
    public CompletableFuture<List<TaskView>> tasksOf(UUID uuid, long now) {
        return queue.submitTx(conn -> {
            String today = DayKey.of(now, zone.get());
            ensureToday(conn, uuid, today, now, rules.get());
            List<TaskView> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT slot, type, target, progress, reward_cents, completed_at "
                            + "FROM player_tasks WHERE uuid=? AND day=? ORDER BY slot")) {
                ps.setString(1, Ids.fmt(uuid));
                ps.setString(2, today);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new TaskView(rs.getInt(1), rs.getString(2), rs.getInt(3),
                                rs.getInt(4), rs.getLong(5), rs.getLong(6) != 0));
                    }
                }
            }
            return Result.success(out);
        }).thenApply(r -> {
            if (!r.ok) throw new IllegalStateException(r.code);
            return r.value;
        });
    }

    // ---------- 缓存补丁 ----------

    private void bumpBalance(UUID uuid, long newBalance) {
        AccountView acc = cache.account(uuid);
        if (acc == null) return;
        cache.putAccount(new AccountView(uuid, acc.name(), newBalance, acc.lastSeen()));
    }
}
