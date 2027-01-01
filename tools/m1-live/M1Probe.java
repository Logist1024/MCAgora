package local;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.util.Result;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Only built in a newly created test directory. No player command, network listener or production hook. */
public final class M1Probe extends JavaPlugin {
    private CountDownLatch gate;
    private PermissionAttachment denied;
    private McAgoraPlugin app;

    @Override public void onEnable() {
        if (!"test".equals(System.getProperty("mcagora.profile")) || !Files.isRegularFile(Path.of("M1-LAB-ONLY"))
                || !"127.0.0.1".equals(Bukkit.getIp())) throw new IllegalStateException("not an isolated lab");
        app = JavaPlugin.getPlugin(McAgoraPlugin.class);
    }

    @Override public void onDisable() { if (gate != null) gate.countDown(); }

    private void ok(String action) { getLogger().info("PROBE_OK " + action); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || args.length != 1 || app == null) return true;
        String action = args[0];
        if ("offline".equals(action) && Bukkit.getOnlinePlayers().isEmpty()) {
            long day = TimeUnit.DAYS.toMillis(1);
            long future = System.currentTimeMillis() + 31 * day;
            app.guilds().autoTransferDue(future, 30 * day).thenAccept(changes -> {
                if (changes.isEmpty()) ok(action);
            });
            return true;
        }
        if ("drain".equals(action) && gate != null) {
            var owner = app.cache().accountByName("M1TestB").uuid();
            for (int i = 0; i < 16; i++) {
                // Submit McAgora's own job, not a callback belonging to this soon-to-be-unloaded classloader.
                app.ledger().wallet().freeze(owner, "lab-drain-" + i, 1, "LAB_DRAIN", System.currentTimeMillis());
            }
            ok(action);
            return true;
        }
        if ("hold".equals(action) && gate == null) {
            CountDownLatch pause = gate = new CountDownLatch(1);
            app.queue().submit(c -> {
                ok(action);
                if (!pause.await(12, TimeUnit.SECONDS)) throw new IllegalStateException("probe deadline");
                return Result.success(null);
            });
        } else if ("resume".equals(action) && gate != null) {
            gate.countDown();
            gate = null;
            ok(action);
        } else {
            var p = Bukkit.getPlayerExact("M1TestA");
            if (p == null || p.isOp()) return true;
            var owner = p.getUniqueId();
            var wallet = app.ledger().wallet();
            switch (action) {
                case "database" -> app.queue().submit(c -> {
                    try (var s = c.createStatement(); var r = s.executeQuery("SELECT sqlite_version()")) {
                        if (r.next()) ok(action + " sqlite=" + r.getString(1) + " jdbc=" + c.getMetaData().getDriverVersion());
                    }
                    return Result.success(null);
                });
                case "resolve-sale" -> app.trades().service().resolve(owner,
                        new java.util.UUID(1, 1), 2, "test-reviewer", "verified 5 to 3 on saved inventory")
                        .thenAccept(r -> { if (r.ok) ok(action); });
                case "deny" -> { denied = p.addAttachment(this, "mcagora.shop", false); ok(action); }
                case "allow" -> { denied.remove(); denied = null; ok(action); }
                case "freeze" -> wallet.freeze(owner, "test-hold", 700, "TEST", System.currentTimeMillis())
                        .thenAccept(r -> { if (r.ok) ok(action); });
                case "release" -> wallet.release(owner, "test-release", "test-hold", 700, System.currentTimeMillis())
                        .thenAccept(r -> { if (r.ok) ok(action); });
                case "resolve" -> app.delivery().receipts(owner, null).thenAccept(history -> {
                    var receipt = history.value.stream().filter(r -> r.state().equals("REVIEW")).findFirst().orElseThrow();
                    app.delivery().resolveReview(owner, receipt.operationId(), receipt.sourceId(), receipt.quantity(),
                            new java.util.UUID(0, 101), "verified inventory after restart", System.currentTimeMillis())
                            .thenAccept(r -> { if (r.ok) ok(action); });
                });
            }
        }
        return true;
    }
}
