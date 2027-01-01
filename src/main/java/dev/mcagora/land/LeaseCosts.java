package dev.mcagora.land;

import dev.mcagora.util.DayKey;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.OptionalLong;

/** 与租约和公款同事务维护的实付区间，首尾日期均含当天。旧库没有成本依据时不按现价补算。 */
public final class LeaseCosts {
    private LeaseCosts() {}

    public static void install(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE land_lease_costs(
                      plot_id INTEGER NOT NULL REFERENCES land_leases(plot_id) ON DELETE CASCADE,
                      first_day TEXT NOT NULL,
                      last_day TEXT NOT NULL CHECK(last_day >= first_day),
                      daily_cents INTEGER NOT NULL CHECK(daily_cents > 0),
                      PRIMARY KEY(plot_id, last_day)
                    )
                    """);
        }
    }

    static void paid(Connection c, long plot, String lastDay, int days, long dailyCents) throws SQLException {
        try (var ps = c.prepareStatement("INSERT INTO land_lease_costs(plot_id,first_day,last_day,daily_cents) "
                + "VALUES(?,?,?,?)")) {
            ps.setLong(1, plot);
            ps.setString(2, DayKey.plusDays(lastDay, 1 - days));
            ps.setString(3, lastDay);
            ps.setLong(4, dailyCents);
            ps.executeUpdate();
        }
    }

    /** 从到期日逆推到明天。未用日期必须刚好覆盖一次；缺段或重叠均保留租约待核对。 */
    static OptionalLong refund(Connection c, long plot, String today, String paidUntil) throws SQLException {
        if (paidUntil.compareTo(today) <= 0) return OptionalLong.of(0);
        long total = 0;
        String through = paidUntil;
        try (var ps = c.prepareStatement("""
                SELECT first_day, last_day, daily_cents FROM land_lease_costs
                WHERE plot_id=? AND last_day>? ORDER BY last_day DESC
                """)) {
            ps.setLong(1, plot);
            ps.setString(2, today);
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (!through.equals(rs.getString(2))) return OptionalLong.empty();
                    String previous = DayKey.plusDays(rs.getString(1), -1);
                    if (previous.compareTo(today) < 0) previous = today;
                    int days = DayKey.diffDays(through, previous);
                    total = Math.addExact(total, Math.multiplyExact(days, rs.getLong(3)));
                    through = previous;
                }
            }
        }
        return through.equals(today) ? OptionalLong.of(total) : OptionalLong.empty();
    }
}
