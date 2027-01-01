package dev.mcagora.listener;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.economy.CombatReward;
import dev.mcagora.util.Money;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;

import java.time.Clock;

/**
 * 击杀奖励直接进入击杀者钱包，怪物 UUID 作为重放保护。不生成可拾取物。
 */
public final class CombatDropListener implements Listener {

    private final McAgoraPlugin plugin;
    private final Clock clock;

    public CombatDropListener(McAgoraPlugin plugin) {
        this(plugin, Clock.systemUTC());
    }

    CombatDropListener(McAgoraPlugin plugin, Clock clock) {
        this.plugin = plugin;
        this.clock = clock;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent e) {
        if (!(e.getEntity() instanceof LivingEntity mob)) return;
        var config = plugin.config();
        if (!config.dropsEnabled()) return;
        // 牛羊鸡等动物、村民、盔甲架被打死不发金币（D-031）
        if (!dev.mcagora.util.Mobs.isMonster(mob.getClass())) return;
        // 裁决 D-020：掉落为全服玩法，不按世界过滤（原记录写“主世界+领地世界”；D-039 后已无独立领地世界）。
        Player player = killerOf(mob);
        if (player == null) return; // 环境/摔落/红石等间接致死不掉
        boolean elite = config.dropsEliteTypes().contains(mob.getType().name());
        int min = elite ? config.dropsEliteMin() : config.dropsNormalMin();
        int max = elite ? config.dropsEliteMax() : config.dropsNormalMax();
        long cents = CombatReward.cents(mob.getUniqueId(), config.dropsChancePercent(), min, max);
        if (cents == 0) return;
        String opId = "combat:" + mob.getUniqueId();
        plugin.ledger().wallet().credit(player.getUniqueId(), opId, cents, "COMBAT", clock.millis())
                .thenAccept(result -> {
                    if (!result.ok) plugin.getLogger().warning("击杀奖励未入账：" + opId + " " + result.code);
                    plugin.scheduler().run(player, () -> {
                        if (!player.isOnline()) return;
                        if (result.ok) plugin.messages().send(player, "wallet.combat", Money.format(cents));
                        else plugin.messages().send(player, "wallet.combat-failed", opId);
                    });
                });
    }

    /** 仅允许近距离玩家、玩家投射物或其近距离驯服生物。 */
    private Player killerOf(LivingEntity mob) {
        var cause = mob.getLastDamageCause();
        if (!(cause instanceof org.bukkit.event.entity.EntityDamageByEntityEvent ev)) return null;
        Entity damager = ev.getDamager();
        if (damager instanceof Player p) {
            return withinRange(p, mob) ? p : null;
        }
        if (damager instanceof Tameable pet && pet.isTamed()
                && pet.getOwner() instanceof Player owner) {
            // 驯服生物击杀：以驯服生物与怪物距离判定（§8.7 口径）
            return withinRange(pet, mob) ? owner : null;
        }
        // 投射物（箭/三叉戟）： shooters 递归一层
        if (damager instanceof org.bukkit.entity.Projectile proj
                && proj.getShooter() instanceof Player shooter) {
            return withinRange(shooter, mob) ? shooter : null;
        }
        return null;
    }

    private boolean withinRange(Entity killer, Entity mob) {
        int range = plugin.config().dropsMaxDistanceBlocks();
        return killer.getWorld().equals(mob.getWorld())
                && killer.getLocation().distanceSquared(mob.getLocation()) <= (double) range * range;
    }

}
