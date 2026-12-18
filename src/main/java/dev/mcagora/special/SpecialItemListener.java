package dev.mcagora.special;

import dev.mcagora.McAgoraPlugin;
import dev.mcagora.audit.AuditLog;
import dev.mcagora.util.Ids;
import org.bukkit.NamespacedKey;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 特殊物品使用监听（§6.1，D-021）：右键触发目录配置的效果；
 * 功能向=耐久道具（不消耗、带冷却），消耗向=一次性（数量 -1）；
 * 冷却按 (uuid, itemId) 记内存，重启清零（可接受，冷却属短时防连点）。
 * 使用写审计 SPECIAL_USE（§11.7 敏感物品留痕）。
 */
public final class SpecialItemListener implements Listener {

    private final McAgoraPlugin plugin;
    private final NamespacedKey idKey;
    /** uuid → (itemId → 冷却截止毫秒)。 */
    private final Map<UUID, Map<String, Long>> cooldowns = new ConcurrentHashMap<>();

    public SpecialItemListener(McAgoraPlugin plugin) {
        this.plugin = plugin;
        this.idKey = new NamespacedKey(plugin, "special_id");
    }

    /** 构造特殊物品（主线程调用；购买发放与 /gadmin giveitem 共用）。 */
    public ItemStack build(SpecialCatalog.Entry entry, int amount) {
        ItemStack item = new ItemStack(entry.material(), amount);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(entry.name()));
        if (!entry.lore().isEmpty()) {
            meta.setLore(entry.lore().stream()
                    .map(l -> color(l.replace("%cooldowns%", String.valueOf(entry.cooldownSeconds()))))
                    .toList());
        }
        meta.setCustomModelData(entry.modelData());
        meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, entry.id());
        item.setItemMeta(meta);
        return item;
    }

    /** 识别特殊物品（只认 PDC）。 */
    public SpecialCatalog.Entry identify(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        String id = item.getItemMeta().getPersistentDataContainer()
                .get(idKey, PersistentDataType.STRING);
        return id == null ? null : plugin.specialCatalog().entry(id);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack hand = e.getItem();
        SpecialCatalog.Entry entry = identify(hand);
        if (entry == null || "NONE".equals(entry.effect())) return;
        e.setCancelled(true); // 阻止原版行为（如纸张/书本误操作）
        Player p = e.getPlayer();
        long now = System.currentTimeMillis();

        // 冷却检查（耐久道具与一次性共用防连点）
        if (entry.cooldownSeconds() > 0) {
            Map<String, Long> mine = cooldowns.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>());
            Long until = mine.get(entry.id());
            if (until != null && until > now) {
                plugin.messages().send(p, "special.cooldown", (until - now) / 1000 + 1);
                return;
            }
            mine.put(entry.id(), now + entry.cooldownSeconds() * 1000L);
        }

        boolean consumed = applyEffect(p, entry);
        if (consumed && hand.getAmount() > 1) {
            hand.setAmount(hand.getAmount() - 1);
            e.getPlayer().getInventory().setItem(e.getHand(), hand);
        } else if (consumed) {
            e.getPlayer().getInventory().setItem(e.getHand(), null);
        }
        long now2 = System.currentTimeMillis();
        plugin.queue().submitTx(conn -> {
            AuditLog.write(conn, now2, Ids.fmt(p.getUniqueId()), AuditLog.SPECIAL_USE, null,
                    entry.id(), "effect=" + entry.effect() + " consumed=" + consumed);
            return dev.mcagora.util.Result.success(null);
        });
    }

    /** @return true = 物品被消耗（一次性）。 */
    private boolean applyEffect(Player p, SpecialCatalog.Entry entry) {
        switch (entry.effect()) {
            case "TELEPORT_HOME" -> {
                if (p.getWorld().getSpawnLocation() != null) {
                    p.teleport(p.getWorld().getSpawnLocation());
                    plugin.messages().send(p, "special.use-tp");
                }
                return false;
            }
            case "NIGHT_VISION" -> {
                p.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, 5 * 60 * 20, 0));
                plugin.messages().send(p, "special.use-buff", "夜视", 5);
                return false;
            }
            case "SLOW_FALL" -> {
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 60 * 20, 0));
                plugin.messages().send(p, "special.use-buff", "缓降", 1);
                return false;
            }
            case "XP_BURST" -> {
                p.giveExp(300);
                plugin.messages().send(p, "special.use-xp", 300);
                return true;
            }
            case "FULL_HEAL" -> {
                var attrMax = p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                if (attrMax != null) {
                    p.setHealth(attrMax.getValue());
                }
                p.addPotionEffect(new PotionEffect(PotionEffectType.ABSORPTION, 20 * 20, 1));
                plugin.messages().send(p, "special.use-heal");
                return true;
            }
            case "LUCKY_BUFF" -> {
                PotionEffectType[] pool = {
                        PotionEffectType.SPEED, PotionEffectType.HASTE,
                        PotionEffectType.JUMP_BOOST, PotionEffectType.REGENERATION,
                        PotionEffectType.STRENGTH
                };
                PotionEffectType picked = pool[java.util.concurrent.ThreadLocalRandom.current()
                        .nextInt(pool.length)];
                p.addPotionEffect(new PotionEffect(picked, 5 * 60 * 20, 0));
                plugin.messages().send(p, "special.use-buff",
                        picked.getKey().getKey(), 5);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private String color(String s) {
        return org.bukkit.ChatColor.translateAlternateColorCodes('&', s);
    }
}
