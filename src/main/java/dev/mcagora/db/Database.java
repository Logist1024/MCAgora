package dev.mcagora.db;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SQLite 访问层（§11.2）：WAL 模式；单写连接只允许写队列线程触碰；
 * 读连接 query_only，供队列线程做只读查询。
 */
public final class Database implements AutoCloseable {

    private static final String DRIVER = "org.sqlite.JDBC";

    private Connection writeConn;
    private final Connection[] readConns;
    private final AtomicInteger readRR = new AtomicInteger();

    private Database(Connection writeConn, Connection[] readConns) {
        this.writeConn = writeConn;
        this.readConns = readConns;
    }

    public static Database open(Path dbFile, int readConnections) throws SQLException {
        try {
            Class.forName(DRIVER);
        } catch (ClassNotFoundException e) {
            throw new SQLException("sqlite JDBC driver not found", e);
        }
        String url = "jdbc:sqlite:" + dbFile.toAbsolutePath();
        Connection[] reads = new Connection[Math.max(1, readConnections)];
        Database db = new Database(DriverManager.getConnection(url), reads);
        try {
            applyPragmas(db.writeConn, false);
            for (int i = 0; i < reads.length; i++) {
                reads[i] = DriverManager.getConnection(url);
                applyPragmas(reads[i], true);
            }
            return db;
        } catch (SQLException | RuntimeException | LinkageError e) {
            try { db.close(); } catch (SQLException close) { e.addSuppressed(close); }
            throw e;
        }
    }

    private static void applyPragmas(Connection c, boolean readOnly) throws SQLException {
        try (var st = c.createStatement()) {
            st.execute("PRAGMA busy_timeout=5000");
            if (readOnly) {
                st.execute("PRAGMA query_only=ON");
            } else {
                // journal_mode 返回当前模式字符串；期望 wal
                try (var rs = st.executeQuery("PRAGMA journal_mode=WAL")) {
                    if (!rs.next() || !"wal".equalsIgnoreCase(rs.getString(1))) {
                        throw new SQLException("无法启用 SQLite WAL 模式");
                    }
                }
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA foreign_keys=ON");
            }
        }
    }

    /** 仅写队列线程调用。 */
    public Connection writeConnection() {
        Connection c = writeConn;
        if (c == null) throw new IllegalStateException("database closed");
        return c;
    }

    /** 只读连接，轮询分配。 */
    public Connection readConnection() {
        int i = Math.floorMod(readRR.getAndIncrement(), readConns.length);
        Connection c = readConns[i];
        if (c == null) throw new IllegalStateException("database closed");
        return c;
    }

    /** WAL checkpoint（备份前调用，§11.8）。须在写队列线程执行。 */
    public void checkpointTruncate() throws SQLException {
        try (var st = writeConnection().createStatement();
             var rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (!rs.next() || rs.getInt(1) != 0 || rs.getInt(2) != 0) {
                throw new SQLException("WAL 尚未完成合并，拒绝复制不完整的主库");
            }
        }
    }

    @Override
    public void close() throws SQLException {
        SQLException first = null;
        Connection w = writeConn;
        writeConn = null;
        if (w != null) {
            try { w.close(); } catch (SQLException e) { first = e; }
        }
        for (Connection c : readConns) {
            if (c == null) continue;
            try { c.close(); } catch (SQLException e) { if (first == null) first = e; }
        }
        if (first != null) throw first;
    }
}
