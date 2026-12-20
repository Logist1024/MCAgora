package dev.mcagora.listener;

import dev.mcagora.McAgoraPlugin;
import org.bukkit.Location;

import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 打怪掉落金币（§8.7）：普通怪 1~3 枚、精英怪（配置清单）10~20 枚。
 * 只认敌对生物（§8.7 的"怪"）；仅当击杀者为玩家或其驯服生物、且击杀时与怪物距离 ≤16 格才掉落；
 * 环境/红石/摔落等间接致死不掉（damage cause 判定）。
 */
public final class CombatDropListener implements Listener {

    private final McAgoraPlugin plugin;

    public CombatDropListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent e) {
        if (!(e.getEntity() instanceof LivingEntity mob)) return;
        if (!(plugin.config().dropsEnabled())) return;
        // 牛羊鸡等动物、村民、盔甲架被打死不发金币（D-031）
        if (!dev.mcagora.util.Mobs.isMonster(mob.getClass())) return;
        // 掉落世界限制（领地世界外为原版规则？§2 主世界原版规则——掉落属玩法发放，默认仅领地世界？）
        // 裁决 D-020：领地世界与主世界均掉落（打怪玩法全服通用，朋友服口径）。
        EntityDamageSource src = killerOf(mob);
        if (src == null) return; // 环境/摔落/红石等间接致死不掉
        Location mobLoc = mob.getLocation();
        boolean elite = eliteTypes().contains(mob.getType().name());
        int min = elite ? plugin.config().dropsEliteMin() : plugin.config().dropsNormalMin();
        int max = elite ? plugin.config().dropsEliteMax() : plugin.config().dropsNormalMax();
        int coins = ThreadLocalRandom.current().nextInt(min, max + 1);
        if (coins <= 0) return;
        ItemStack coin = plugin.coinItem().create(coins);
        mobLoc.getWorld().dropItemNaturally(mobLoc, coin);
    }

    private record EntityDamageSource(Player player, Tameable pet) {}

    /** 击杀者 = 玩家（距离≤16）或其驯服生物（距离≤16）；否则 null。 */
    private EntityDamageSource killerOf(LivingEntity mob) {
        var cause = mob.getLastDamageCause();
        if (!(cause instanceof org.bukkit.event.entity.EntityDamageByEntityEvent ev)) return null;
        Entity damager = ev.getDamager();
        if (damager instanceof Player p) {
            return withinRange(p, mob) ? new EntityDamageSource(p, null) : null;
        }
        if (damager instanceof Tameable pet && pet.isTamed()
                && pet.getOwner() instanceof Player owner) {
            // 驯服生物击杀：以驯服生物与怪物距离判定（§8.7 口径）
            return withinRange(pet, mob) ? new EntityDamageSource(owner, pet) : null;
        }
        // 投射物（箭/三叉戟）： shooters 递归一层
        if (damager instanceof org.bukkit.entity.Projectile proj
                && proj.getShooter() instanceof Player shooter) {
            return withinRange(shooter, mob) ? new EntityDamageSource(shooter, null) : null;
        }
        return null;
    }

    private boolean withinRange(Entity killer, Entity mob) {
        int range = plugin.config().dropsMaxDistanceBlocks();
        return killer.getLocation().distanceSquared(mob.getLocation()) <= (double) range * range;
    }

    private List<String> eliteTypes() {
        return plugin.config().dropsEliteTypes();
    }
}
