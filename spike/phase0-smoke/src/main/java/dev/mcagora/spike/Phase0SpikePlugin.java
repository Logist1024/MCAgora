package dev.mcagora.spike;

import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Phase 0 spike plugin: proves (a) the Spigot API for MC 26.1.2 loads this plugin
 * compiled with --release 25, and (b) SQLite + WAL create/read/write/rollback
 * works from inside the server JVM.
 */
public final class Phase0SpikePlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        // Note: PluginDescriptionFile.getApiVersion() no longer exists in the
        // 26.1.2 API (found during this spike) — do not reference it here.
        getLogger().info("Phase0Spike onEnable: server=" + getServer().getVersion()
                + ", bukkit=" + getServer().getBukkitVersion()
                + ", java=" + System.getProperty("java.version"));

        Path dir = getDataFolder().toPath();
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            getLogger().severe("PHASE0 SMOKE: FAIL create data folder: " + e);
            return;
        }

        // Keep a dedicated copy so the "insert -> rollback" case cannot be
        // confused by leftovers from the standalone run.
        Path db = dir.resolve("spike.db");
        try {
            Files.deleteIfExists(db);
            Files.deleteIfExists(dir.resolve("spike.db-wal"));
            Files.deleteIfExists(dir.resolve("spike.db-shm"));
        } catch (Exception e) {
            getLogger().warning("could not clear old spike db: " + e);
        }

        runSqliteSmoke(db);
    }

    private void runSqliteSmoke(Path db) {
        String url = "jdbc:sqlite:" + db.toAbsolutePath();
        try (Connection conn = DriverManager.getConnection(url)) {
            boolean pass = true;

            // 1. WAL mode
            String mode;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA journal_mode=WAL")) {
                mode = rs.next() ? rs.getString(1) : "(none)";
            }
            getLogger().info("PHASE0 journal_mode=" + mode);
            pass &= "wal".equalsIgnoreCase(mode);

            // 2. create table
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("CREATE TABLE IF NOT EXISTS smoke (id INTEGER PRIMARY KEY, val TEXT NOT NULL)");
            }

            // 3. write + read back
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO smoke(val) VALUES (?)")) {
                ps.setString(1, "hello-26.1.2");
                ps.executeUpdate();
            }
            String read;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT val FROM smoke WHERE id = 1")) {
                read = rs.next() ? rs.getString(1) : "(no row)";
            }
            getLogger().info("PHASE0 readback=" + read);
            pass &= "hello-26.1.2".equals(read);

            // 4. transaction rollback: delete must NOT persist after rollback
            conn.setAutoCommit(false);
            int deleted;
            try (Statement st = conn.createStatement()) {
                deleted = st.executeUpdate("DELETE FROM smoke");
            }
            conn.rollback();
            conn.setAutoCommit(true);
            int after;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM smoke")) {
                after = rs.next() ? rs.getInt(1) : -1;
            }
            getLogger().info("PHASE0 rollback deleted=" + deleted + " rowsAfterRollback=" + after);
            pass &= (deleted == 1 && after == 1);

            getLogger().info("PHASE0 SQLITE SMOKE: " + (pass ? "PASS" : "FAIL"));
        } catch (Exception e) {
            getLogger().severe("PHASE0 SQLITE SMOKE: FAIL " + e);
        }
    }

    @Override
    public void onDisable() {
        getLogger().info("Phase0Spike disabled");
    }
}
