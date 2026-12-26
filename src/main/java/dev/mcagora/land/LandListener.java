package dev.mcagora.land;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.guild.Role;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 领地保护（决策 D-039~D-042/D-045）：仅主世界、按区块、全高。
 * 高频事件只做整数区块运算 + 内存缓存查询（不触碰 SQLite）。
 * - 普通领地：非本公会成员禁止破坏/放置/使用/开容器/开门（可通行）；
 * - 高级领地：除会长/干部外禁止进入与交互（含本会普通成员）；
 * - 出生点双圈：16 格内禁止破坏/放置（OP 可绕过）；16~128 格仅禁止租地（在 LandService 判定）；
 * - 跨区块 actionbar 提示（决策 D-045）；OP 默认绕过（land.op-bypass 可关）。
 */
public final class LandListener implements Listener {

    private final McAgoraPlugin plugin;
    /** 移动类提示节流：uuid → 上次提示毫秒。 */
    private final Map<UUID, Long> moveWarnAt = new ConcurrentHashMap<>();
    /** 进入提示节流：uuid → 上次 actionbar 毫秒（同一玩家 1 秒内最多一次）。 */
    private final Map<UUID, Long> enterAt = new ConcurrentHashMap<>();
    /** 上次所在区块 key（跨区块判定）。 */
    private final Map<UUID, Long> lastChunk = new ConcurrentHashMap<>();
    /** 载具上一合法位置（进入高级领地回退用）。 */
    private final Map<UUID, Location> vehicleLastLegal = new ConcurrentHashMap<>();

    public LandListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- 世界 / 出生点 ----------

    private boolean isLandWorld(Location loc) {
        World w = plugin.landWorld();
        return w != null && loc.getWorld() != null && loc.getWorld().equals(w);
    }

    /** 出生点保护区判定（水平距离 < spawnProtectRadius；OP 可绕过；无玩家时按保护处理）。 */
    private boolean inSpawnProtect(Player p, Location loc) {
        LandRules r = plugin.config().land();
        if (r.spawnProtectRadius() <= 0) return false;
        if (p != null && r.opBypass() && p.isOp()) return false;
        return r.inSpawnProtect(loc.getX(), loc.getZ());
    }

    /** 不含 OP 绕过的纯区域判定（爆炸等无玩家来源时使用）。 */
    private boolean inSpawnZone(Location loc) {
        return plugin.config().land().inSpawnProtect(loc.getX(), loc.getZ());
    }

    // ---------- 权限核心（内存判定，无 IO） ----------

    /** 是否可交互该区块：自由区块=是；普通=本会成员；高级=会长/干部；OP 绕过。 */
    private boolean canInteract(Player p, long plotKey) {
        if (plugin.config().land().opBypass() && p.isOp()) return true;
        LeaseView lease = plugin.land().lease(plotKey);
        if (lease == null) return true; // 自由区块不受保护
        GuildSnapshot guild = plugin.cache().guild(lease.guildId());
        if (guild == null) return true; // 公会已不存在（对账流程将释放），期间不拦
        Role role = guild.roleOf(p.getUniqueId());
        if (lease.isNormal()) return role != null;
        return role != null && role.rank() >= Role.OFFICER.rank();
    }

    /** 是否可进入（仅高级领地拦进入；普通可通行）。 */
    private boolean canEnter(Player p, long plotKey) {
        LeaseView lease = plugin.land().lease(plotKey);
        if (lease == null || lease.isNormal()) return true;
        return canInteract(p, plotKey);
    }

    private void warnOnce(Player p, String key, Object... args) {
        long now = System.currentTimeMillis();
        Long last = moveWarnAt.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        moveWarnAt.put(p.getUniqueId(), now);
        plugin.messages().send(p, key, args);
    }

    /** 跨区块进入提示（actionbar；1 秒内最多一次）。 */
    private void notifyEnter(Player p, long plotKey) {
        LeaseView lease = plugin.land().lease(plotKey);
        if (lease == null) return;
        long now = System.currentTimeMillis();
        Long last = enterAt.get(p.getUniqueId());
        if (last != null && now - last < 1000) return;
        enterAt.put(p.getUniqueId(), now);
        GuildSnapshot owner = plugin.cache().guild(lease.guildId());
        String tag = owner == null ? "?" : owner.tag();
        int cx = ChunkMath.cxOf(plotKey);
        int cz = ChunkMath.czOf(plotKey);
        String text = plugin.messages().raw(
                lease.isNormal() ? "land.enter-claim" : "land.enter-premium", cx, cz, tag);
        try {
            p.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    TextComponent.fromLegacyText(text));
        } catch (Throwable ignored) {
            // 动作条不可用时静默降级（不阻塞移动）
        }
    }

    // ---------- 方块破坏 / 放置（含出生点保护） ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!isLandWorld(b.getLocation())) return;
        if (inSpawnProtect(e.getPlayer(), b.getLocation())) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.spawn-protected",
                    plugin.config().land().spawnProtectRadius());
            return;
        }
        long plot = ChunkMath.keyAt(b.getX(), b.getZ());
        if (!canInteract(e.getPlayer(), plot)) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlock();
        if (!isLandWorld(b.getLocation())) return;
        if (inSpawnProtect(e.getPlayer(), b.getLocation())) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.spawn-protected",
                    plugin.config().land().spawnProtectRadius());
            return;
        }
        long plot = ChunkMath.keyAt(b.getX(), b.getZ());
        if (!canInteract(e.getPlayer(), plot)) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    // ---------- 交互 / 容器 / 门（含右键使用物品） ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK && e.getAction() != Action.PHYSICAL) return;
        Block b = e.getClickedBlock();
        if (b == null || !isLandWorld(b.getLocation())) return;
        long plot = ChunkMath.keyAt(b.getX(), b.getZ());
        if (!canInteract(e.getPlayer(), plot)) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        if (!isLandWorld(e.getBlock().getLocation())) return;
        if (inSpawnProtect(e.getPlayer(), e.getBlock().getLocation())) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.spawn-protected",
                    plugin.config().land().spawnProtectRadius());
            return;
        }
        if (!canInteract(e.getPlayer(), ChunkMath.keyAt(e.getBlock().getX(), e.getBlock().getZ()))) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (!isLandWorld(e.getBlock().getLocation())) return;
        if (inSpawnProtect(e.getPlayer(), e.getBlock().getLocation())) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.spawn-protected",
                    plugin.config().land().spawnProtectRadius());
            return;
        }
        if (!canInteract(e.getPlayer(), ChunkMath.keyAt(e.getBlock().getX(), e.getBlock().getZ()))) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent e) {
        Location loc = e.getEntity().getLocation();
        if (!isLandWorld(loc)) return;
        if (!(e.getRemover() instanceof Player p)) return;
        if (inSpawnProtect(p, loc)) {
            e.setCancelled(true);
            warnOnce(p, "land.spawn-protected", plugin.config().land().spawnProtectRadius());
            return;
        }
        if (!canInteract(p, ChunkMath.keyAt(loc.getBlockX(), loc.getBlockZ()))) {
            e.setCancelled(true);
        }
    }

    /** 爆炸/火焰等非玩家来源对出生点悬挂物的破坏（D-049）。 */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingDamage(org.bukkit.event.entity.EntityDamageEvent e) {
        if (!(e.getEntity() instanceof org.bukkit.entity.Hanging)) return;
        Location loc = e.getEntity().getLocation();
        if (isLandWorld(loc) && inSpawnZone(loc)) {
            e.setCancelled(true);
        }
    }

    // ---------- 爆炸 / 火势 ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> isLandWorld(b.getLocation())
                && (plugin.land().lease(ChunkMath.keyAt(b.getX(), b.getZ())) != null
                    || inSpawnZone(b.getLocation())));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> isLandWorld(b.getLocation())
                && (plugin.land().lease(ChunkMath.keyAt(b.getX(), b.getZ())) != null
                    || inSpawnZone(b.getLocation())));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        Block b = e.getBlock();
        if (!isLandWorld(b.getLocation())) return;
        if (inSpawnProtect(e.getPlayer(), b.getLocation())) {
            e.setCancelled(true);
            return;
        }
        if (plugin.land().lease(ChunkMath.keyAt(b.getX(), b.getZ())) == null) return;
        boolean byAllowedPlayer = e.getPlayer() != null
                && canInteract(e.getPlayer(), ChunkMath.keyAt(b.getX(), b.getZ()))
                && e.getCause() == BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL;
        if (!byAllowedPlayer) {
            e.setCancelled(true);
        }
    }

    // ---------- 移动：高级领地拦截 + 跨区块提示 ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null || !isLandWorld(to)) {
            lastChunk.remove(e.getPlayer().getUniqueId());
            return;
        }
        if (from.getBlockX() == to.getBlockX() && from.getBlockZ() == to.getBlockZ()) {
            return; // 同一方块内移动不处理
        }
        long toKey = ChunkMath.keyAt(to.getBlockX(), to.getBlockZ());
        if (!canEnter(e.getPlayer(), toKey)) {
            boolean leading = false;
            for (Entity entity : e.getPlayer().getNearbyEntities(8, 8, 8)) {
                if (entity instanceof LivingEntity living && living.isLeashed()
                        && e.getPlayer().equals(living.getLeashHolder())) {
                    leading = true;
                    break;
                }
            }
            e.setTo(from);
            if (leading) {
                warnOnce(e.getPlayer(), "land.deny-lead");
            } else {
                warnOnce(e.getPlayer(), "land.deny-entry");
            }
            return;
        }
        Long prev = lastChunk.put(e.getPlayer().getUniqueId(), toKey);
        if (prev == null || prev != toKey) {
            notifyEnter(e.getPlayer(), toKey);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        Location to = e.getTo();
        if (to == null || !isLandWorld(to)) return;
        long toKey = ChunkMath.keyAt(to.getBlockX(), to.getBlockZ());
        if (canEnter(e.getPlayer(), toKey)) {
            lastChunk.put(e.getPlayer().getUniqueId(), toKey);
            notifyEnter(e.getPlayer(), toKey);
            return;
        }
        e.setCancelled(true);
        String key = e.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                ? "land.deny-pearl" : "land.deny-entry";
        warnOnce(e.getPlayer(), key);
    }

    // ---------- 投射物落点 ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onProjectileHit(ProjectileHitEvent e) {
        Projectile proj = e.getEntity();
        if (!isLandWorld(proj.getLocation())) return;
        long plot = ChunkMath.keyAt(proj.getLocation().getBlockX(), proj.getLocation().getBlockZ());
        LeaseView lease = plugin.land().lease(plot);
        if (lease == null || lease.isNormal()) return;
        if (!(proj.getShooter() instanceof Player shooter)) return;
        if (!canEnter(shooter, plot)) {
            proj.remove();
            if (e.getEntityType() == org.bukkit.entity.EntityType.FISHING_BOBBER
                    || e.getEntityType() == org.bukkit.entity.EntityType.SNOWBALL) {
                e.setCancelled(true);
            }
        }
    }

    // ---------- 载具与坐骑 ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMount(EntityMountEvent e) {
        if (!(e.getEntity() instanceof Player rider)) return;
        Location loc = e.getMount().getLocation();
        if (!isLandWorld(loc)) return;
        long plot = ChunkMath.keyAt(loc.getBlockX(), loc.getBlockZ());
        if (!canEnter(rider, plot)) {
            e.setCancelled(true);
            warnOnce(rider, "land.deny-entry");
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onVehicleMove(VehicleMoveEvent e) {
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null || !isLandWorld(to)) return;
        vehicleLastLegal.put(e.getVehicle().getUniqueId(), from.clone());
        boolean blocked = false;
        for (Entity passenger : e.getVehicle().getPassengers()) {
            if (passenger instanceof Player p) {
                long toKey = ChunkMath.keyAt(to.getBlockX(), to.getBlockZ());
                if (!canEnter(p, toKey)) {
                    blocked = true;
                    warnOnce(p, "land.deny-entry");
                }
            }
        }
        if (blocked) {
            e.getVehicle().teleport(from);
        }
    }
}
