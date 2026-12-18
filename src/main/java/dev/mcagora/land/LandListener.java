package dev.mcagora.land;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.guild.Role;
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
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 领地保护（§5.3/§5.4/§11.5，决策 D-003/D-013/D-014）：
 * 高频事件只做整数网格运算 + 内存缓存查询（不触碰 SQLite，§P1 约束 7）。
 * - 普通领地：非本公会成员禁止破坏/放置/使用/开容器/开门（可通行）；
 * - 高级领地：除会长/干部外禁止进入与交互（含本会普通成员）；
 *   拦截清单：移动/传送/投射物落点（末影珍珠取消传送）/载具坐骑进入/拴绳牵引（尽力而为）；
 * - 爆炸毁坏方块与火势蔓延默认拦截；OP 默认绕过（land.op-bypass 可关）。
 */
public final class LandListener implements Listener {

    private final McAgoraPlugin plugin;
    /** 移动类提示节流：uuid → 上次提示毫秒。 */
    private final Map<UUID, Long> moveWarnAt = new ConcurrentHashMap<>();
    /** 载具上一合法位置（进入高级领地回退用）。 */
    private final Map<UUID, Location> vehicleLastLegal = new ConcurrentHashMap<>();

    public LandListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    // ---------- 权限核心（内存判定，无 IO） ----------

    private boolean isLandWorld(Location loc) {
        World w = plugin.landWorld();
        return w != null && loc.getWorld() != null && loc.getWorld().equals(w);
    }

    /** 是否可交互该地块：自由地块=是；普通=本会成员；高级=会长/干部；OP 绕过。 */
    private boolean canInteract(Player p, int plotId) {
        if (plugin.config().land().opBypass() && p.isOp()) return true;
        LeaseView lease = plugin.land().lease(plotId);
        if (lease == null) return true; // 自由地块不受保护（决策 D-003）
        GuildSnapshot guild = plugin.cache().guild(lease.guildId());
        if (guild == null) return true; // 公会已不存在（对账流程将释放），期间不拦
        Role role = guild.roleOf(p.getUniqueId());
        if (lease.isNormal()) return role != null;
        return role != null && role.rank() >= Role.OFFICER.rank();
    }

    /** 是否可进入（仅高级领地拦进入；普通可通行）。 */
    private boolean canEnter(Player p, int plotId) {
        LeaseView lease = plugin.land().lease(plotId);
        if (lease == null || lease.isNormal()) return true;
        return canInteract(p, plotId);
    }

    private void warnOnce(Player p, String key, Object... args) {
        long now = System.currentTimeMillis();
        Long last = moveWarnAt.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        moveWarnAt.put(p.getUniqueId(), now);
        plugin.messages().send(p, key, args);
    }

    // ---------- 方块破坏 / 放置 ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!isLandWorld(b.getLocation())) return;
        int plot = GridMath.plotAt(b.getX(), b.getZ());
        if (!canInteract(e.getPlayer(), plot)) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlock();
        if (!isLandWorld(b.getLocation())) return;
        int plot = GridMath.plotAt(b.getX(), b.getZ());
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
        int plot = GridMath.plotAt(b.getX(), b.getZ());
        if (!canInteract(e.getPlayer(), plot)) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        if (!isLandWorld(e.getBlock().getLocation())) return;
        if (!canInteract(e.getPlayer(), GridMath.plotAt(e.getBlock().getX(), e.getBlock().getZ()))) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (!isLandWorld(e.getBlock().getLocation())) return;
        if (!canInteract(e.getPlayer(), GridMath.plotAt(e.getBlock().getX(), e.getBlock().getZ()))) {
            e.setCancelled(true);
            warnOnce(e.getPlayer(), "land.deny-interact");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent e) {
        if (!isLandWorld(e.getEntity().getLocation())) return;
        if (!(e.getRemover() instanceof Player p)) return;
        if (!canInteract(p, GridMath.plotAt(
                e.getEntity().getLocation().getBlockX(), e.getEntity().getLocation().getBlockZ()))) {
            e.setCancelled(true);
        }
    }

    // ---------- 爆炸 / 火势（决策 D-013：领地内默认拦截，不波及周边） ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> isLandWorld(b.getLocation())
                && plugin.land().lease(GridMath.plotAt(b.getX(), b.getZ())) != null);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> isLandWorld(b.getLocation())
                && plugin.land().lease(GridMath.plotAt(b.getX(), b.getZ())) != null);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        Block b = e.getBlock();
        if (!isLandWorld(b.getLocation())) return;
        if (plugin.land().lease(GridMath.plotAt(b.getX(), b.getZ())) == null) return;
        boolean byAllowedPlayer = e.getPlayer() != null
                && canInteract(e.getPlayer(), GridMath.plotAt(b.getX(), b.getZ()))
                && e.getCause() == BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL;
        if (!byAllowedPlayer) {
            e.setCancelled(true); // 火势蔓延/岩浆/闪电等一切非人为点燃
        }
    }

    // ---------- 进入拦截（仅高级领地；普通领地外人可通行） ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location from = e.getFrom();
        Location to = e.getTo();
        if (to == null || !isLandWorld(to)) return;
        if (from.getBlockX() == to.getBlockX() && from.getBlockZ() == to.getBlockZ()
                && from.getBlockY() == to.getBlockY()) return;
        int toPlot = GridMath.plotAt(to.getBlockX(), to.getBlockZ());
        if (canEnter(e.getPlayer(), toPlot)) {
            return;
        }
        // 拴绳牵引进入（尽力而为，决策 D-014）：同时牵引被拴生物时同样拦截
        boolean leading = false;
        for (Entity entity : e.getPlayer().getNearbyEntities(8, 8, 8)) {
            if (entity instanceof LivingEntity living && living.isLeashed()
                    && e.getPlayer().equals(living.getLeashHolder())) {
                leading = true;
                break;
            }
        }
        // 回退到水平移动前位置（防卡门缝）
        e.setTo(from);
        if (leading) {
            warnOnce(e.getPlayer(), "land.deny-lead");
        } else {
            warnOnce(e.getPlayer(), "land.deny-entry");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        Location to = e.getTo();
        if (to == null || !isLandWorld(to)) return;
        int toPlot = GridMath.plotAt(to.getBlockX(), to.getBlockZ());
        if (canEnter(e.getPlayer(), toPlot)) return;
        e.setCancelled(true);
        // 末影珍珠等投射物传送单独提示（§11.5）
        String key = e.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                ? "land.deny-pearl" : "land.deny-entry";
        warnOnce(e.getPlayer(), key);
    }

    // ---------- 投射物落点（雪球/鱼竿等，末影珍珠走 onTeleport） ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onProjectileHit(ProjectileHitEvent e) {
        Projectile proj = e.getEntity();
        if (!isLandWorld(proj.getLocation())) return;
        int plot = GridMath.plotAt(proj.getLocation().getBlockX(), proj.getLocation().getBlockZ());
        LeaseView lease = plugin.land().lease(plot);
        if (lease == null || lease.isNormal()) return; // 仅高级领地拦投射物落点
        if (!(proj.getShooter() instanceof Player shooter)) return;
        if (!canEnter(shooter, plot)) {
            proj.remove();
            if (e.getEntityType() == org.bukkit.entity.EntityType.FISHING_BOBBER
                    || e.getEntityType() == org.bukkit.entity.EntityType.SNOWBALL) {
                e.setCancelled(true);
            }
        }
    }

    // ---------- 载具与坐骑（§11.5） ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMount(EntityMountEvent e) {
        if (!(e.getEntity() instanceof Player rider)) return;
        Location loc = e.getMount().getLocation();
        if (!isLandWorld(loc)) return;
        int plot = GridMath.plotAt(loc.getBlockX(), loc.getBlockZ());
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
                int toPlot = GridMath.plotAt(to.getBlockX(), to.getBlockZ());
                if (!canEnter(p, toPlot)) {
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
