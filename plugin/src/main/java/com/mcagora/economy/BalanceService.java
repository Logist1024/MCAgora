package com.mcagora.economy;

import com.mcagora.audit.AuditLogger;
import com.mcagora.core.ConfigManager;
import com.mcagora.storage.Database;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 余额服务：账户、1:1 兑换（§4.4）、以及事务内的余额原子调整（供资金池/退款复用）。
 *
 * <p><b>线程模型</b>：命令路径方法供主线程调用（内部 submitSync 等待，毫秒级）；
 * {@code conn} 系列方法仅供串行队列事务体内使用。</p>
 *
 * <p><b>兑换原子性</b>：「数物品 → 事务落账 → 改背包」，背包步骤若异常失败由补偿事务回补余额，
 * 保证「账物一致」（§11.3）。</p>
 */
public final class BalanceService {

    private final JavaPlugin plugin;
    private final Database db;
    private final ConfigManager config;
    private final CoinItem coinItem;

    public BalanceService(JavaPlugin plugin, Database db, ConfigManager config, CoinItem coinItem) {
        this.plugin = plugin;
        this.db = db;
        this.config = config;
        this.coinItem = coinItem;
    }

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /** 余额（分）。账户不存在返回 0。 */
    public long balance(UUID uuid) {
        try {
            Long v = db.read(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT balance_cents FROM player_accounts WHERE uuid=?")) {
                    ps.setString(1, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getLong(1) : 0L;
                    }
                }
            });
            return v == null ? 0L : v;
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "读取余额失败: " + uuid, e);
            return 0L;
        }
    }

    /** 是否已有账户。 */
    public boolean accountExists(UUID uuid) {
        try {
            Boolean v = db.read(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT 1 FROM player_accounts WHERE uuid=?")) {
                    ps.setString(1, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next();
                    }
                }
            });
            return v != null && v;
        } catch (SQLException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // 账户维护
    // ------------------------------------------------------------------

    /** 幂等建账户 / 刷新名字（玩家进服或首次涉及资金操作时调用）。 */
    public void ensureAccount(UUID uuid, String name) {
        db.submit("ensure-account", conn -> {
            ensureAccount(conn, uuid, name);
            return null;
        }).exceptionally(e -> {
            plugin.getLogger().log(Level.SEVERE, "建账户失败: " + name, e);
            return null;
        });
    }

    /** 事务体内：幂等建账户。 */
    void ensureAccount(Connection conn, UUID uuid, String name) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO player_accounts(uuid, name, balance_cents, created_at, updated_at)
                VALUES (?, ?, 0, ?, ?)
                ON CONFLICT(uuid) DO UPDATE SET name=excluded.name, updated_at=excluded.updated_at
                """)) {
            ps.setString(1, uuid.toString());
            ps.setString(2, name);
            ps.setLong(3, now);
            ps.setLong(4, now);
            ps.executeUpdate();
        }
    }

    /**
     * 事务体内：余额原子调整（资金池/退款/兑换共用）。
     *
     * @param deltaCents 正数入账、负数扣账（扣后为负则抛异常回滚）
     * @return 调整后余额
     */
    public long adjustBalance(Connection conn, UUID uuid, String name, long deltaCents) throws SQLException {
        ensureAccount(conn, uuid, name);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE player_accounts SET balance_cents = balance_cents + ?, updated_at=? WHERE uuid=?")) {
            ps.setLong(1, deltaCents);
            ps.setLong(2, System.currentTimeMillis());
            ps.setString(3, uuid.toString());
            ps.executeUpdate();
        }
        return balanceOf(conn, uuid);
    }

    /** 事务体内：读余额。 */
    public long balanceOf(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT balance_cents FROM player_accounts WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    // ------------------------------------------------------------------
    // 兑换（主线程调用）
    // ------------------------------------------------------------------

    /** 兑换结果。 */
    public record Result(boolean success, String message) {
    }

    /**
     * 金币物品 → 余额（/balance deposit）。
     * 流程：主线程数金币 → 串行事务入账+审计 → 主线程移除金币；移除不足时补偿回冲。
     *
     * @param coins 指定枚数；0 表示 all
     */
    public Result deposit(Player player, int coins) {
        int held = coinItem.count(player.getInventory());
        int amount = coins == 0 ? held : coins;
        if (amount <= 0) {
            return new Result(false, "你没有可兑换的" + config.coinDisplayName() + "物品");
        }
        if (amount > held) {
            return new Result(false, "金币不足：背包只有 " + held + " 枚，请求 " + amount + " 枚");
        }
        long cents = Money.coinsToCents(amount, config.coinExchangeRate());
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        try {
            long newBalance = db.submitSync("exchange-deposit", conn -> {
                long after = adjustBalance(conn, uuid, name, cents);
                AuditLogger.log(conn, name, AuditLogger.EXCHANGE_DEPOSIT, cents,
                        name, "coins=" + amount + " rate=" + config.coinExchangeRate());
                return after;
            });
            int removed = coinItem.remove(player.getInventory(), amount);
            if (removed < amount) {
                // 极端兜底：移除不足（并发干预），回冲差额
                long refundCents = Money.coinsToCents(amount - removed, config.coinExchangeRate());
                db.submitSync("exchange-deposit-compensate", conn -> {
                    adjustBalance(conn, uuid, name, -refundCents);
                    AuditLogger.log(conn, name, AuditLogger.EXCHANGE_WITHDRAW_COMPENSATE, -refundCents,
                            name, "deposit 补偿回冲 removed=" + removed + "/" + amount);
                    return null;
                });
                plugin.getLogger().warning("deposit 移除金币不足，已回冲: " + removed + "/" + amount);
            }
            return new Result(true, "兑换成功：" + amount + " 枚金币 → " + Money.format(cents)
                    + " 金币余额（当前余额 " + Money.format(newBalance) + "）");
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "deposit 事务失败: " + name, e);
            return new Result(false, "兑换失败（事务已回滚），请稍后再试");
        }
    }

    /**
     * 余额 → 金币物品（/balance withdraw，数量为正整数枚）。
     * 流程：主线程预检背包空间 → 串行事务扣款+审计 → 主线程放物品；放置不足时按枚数补偿回款。
     */
    public Result withdraw(Player player, long coins) {
        if (coins <= 0) {
            return new Result(false, "提现数量必须为正整数（枚）");
        }
        int space = coinItem.spaceFor(player.getInventory());
        if (coins > space) {
            return new Result(false, "背包空间不足：最多还能放入 " + space + " 枚金币");
        }
        long cents = Money.coinsToCents(coins, config.coinExchangeRate());
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        try {
            long newBalance = db.submitSync("exchange-withdraw", conn -> {
                long before = balanceOf(conn, uuid);
                if (before < cents) {
                    throw new SQLException("余额不足: " + Money.format(before) + " < " + Money.format(cents));
                }
                long after = adjustBalance(conn, uuid, name, -cents);
                AuditLogger.log(conn, name, AuditLogger.EXCHANGE_WITHDRAW, cents,
                        name, "coins=" + coins + " rate=" + config.coinExchangeRate());
                return after;
            });
            int placed = coinItem.add(player.getInventory(), (int) Math.min(coins, Integer.MAX_VALUE));
            if (placed < coins) {
                long refundCents = Money.coinsToCents(coins - placed, config.coinExchangeRate());
                db.submitSync("exchange-withdraw-compensate", conn -> {
                    adjustBalance(conn, uuid, name, refundCents);
                    AuditLogger.log(conn, name, AuditLogger.EXCHANGE_WITHDRAW_COMPENSATE, refundCents,
                            name, "withdraw 补偿回款 placed=" + placed + "/" + coins);
                    return null;
                });
                plugin.getLogger().warning("withdraw 放置金币不足，已按枚数回款: " + placed + "/" + coins);
            }
            return new Result(true, "提现成功：" + Money.format(cents) + " 余额 → " + coins
                    + " 枚金币（当前余额 " + Money.format(newBalance) + "）");
        } catch (SQLException e) {
            plugin.getLogger().log(Level.WARNING, "withdraw 事务失败: " + name + ": " + e.getMessage());
            if (e.getMessage() != null && e.getMessage().startsWith("余额不足")) {
                return new Result(false, "余额不足");
            }
            return new Result(false, "提现失败（事务已回滚），请稍后再试");
        }
    }

    /** 供压测：直接以「分」给玩家入账（服务器系统发放路径，走队列+审计）。 */
    public void grantSystemCents(UUID uuid, String name, long cents, String reason) {
        db.submit("system-grant", conn -> {
            adjustBalance(conn, uuid, name, cents);
            AuditLogger.log(conn, "SERVER", "system_grant", cents, name, reason);
            return null;
        });
    }

    /** 事务体（连接自增）辅助：当前连接的下一个自增值（压测/初始化校验用）。 */
    public long lastInsertId(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT last_insert_rowid()")) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }
}
