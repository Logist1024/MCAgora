package dev.mcagora.market;

import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 物品序列化（§4.6 发货统一模式）：仅在主线程调用（§P1 约束 4）。
 * 方案：YamlConfiguration 内嵌 ItemStack（官方 ConfigurationSerializable 通道，
 * 覆盖名称/附魔/耐久等全部 meta），另将 PDC 键值单独导出为附加段做双保险
 * （金币/特殊物品的 PDC 身份必须跨重启保留）。
 * 存入 DB 的是本方法产出的不透明 byte[]，领域层不解析。
 */
public final class ItemCodec {

    private static final NamespacedKey[] PDC_KEYS = {
            new NamespacedKey("mcagora", "coin_face"),
            new NamespacedKey("mcagora", "special_id")
    };

    private ItemCodec() {}

    /** 主线程调用。 */
    public static byte[] encode(Plugin plugin, ItemStack item) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("item", item);
        StringBuilder pdc = new StringBuilder();
        if (item.hasItemMeta()) {
            ItemMeta meta = item.getItemMeta();
            for (NamespacedKey key : PDC_KEYS) {
                if (meta.getPersistentDataContainer().has(key, PersistentDataType.LONG)) {
                    pdc.append(key.getKey()).append(":L:")
                            .append(meta.getPersistentDataContainer()
                                    .get(key, PersistentDataType.LONG)).append(';');
                } else if (meta.getPersistentDataContainer().has(key, PersistentDataType.STRING)) {
                    pdc.append(key.getKey()).append(":S:")
                            .append(meta.getPersistentDataContainer()
                                    .get(key, PersistentDataType.STRING)).append(';');
                }
            }
        }
        yaml.set("pdc", pdc.toString());
        return yaml.saveToString().getBytes(StandardCharsets.UTF_8);
    }

    /** 主线程调用；损坏数据返回 null（上层转邮箱占位并告警，不抛出）。 */
    public static ItemStack decode(Plugin plugin, byte[] bytes) {
        try {
            String s = new String(bytes, StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(s);
            ItemStack item = yaml.getItemStack("item");
            if (item == null) return null;
            String pdc = yaml.getString("pdc", "");
            if (!pdc.isEmpty() && item.getItemMeta() != null) {
                ItemMeta meta = item.getItemMeta();
                for (String entry : pdc.split(";")) {
                    if (entry.isEmpty()) continue;
                    String[] parts = entry.split(":", 3);
                    if (parts.length != 3) continue;
                    NamespacedKey key = new NamespacedKey("mcagora", parts[0]);
                    try {
                        if ("L".equals(parts[1])) {
                            meta.getPersistentDataContainer().set(key,
                                    PersistentDataType.LONG, Long.parseLong(parts[2]));
                        } else if ("S".equals(parts[1])) {
                            meta.getPersistentDataContainer().set(key,
                                    PersistentDataType.STRING, parts[2]);
                        }
                    } catch (IllegalArgumentException ignored) {
                        // 未知键名（旧版本残留），跳过
                    }
                }
                item.setItemMeta(meta);
            }
            return item;
        } catch (Exception e) {
            return null;
        }
    }

    /** 物品展示名（落库快照/网页列表用）。 */
    public static String nameOf(ItemStack item) {
        if (item.hasItemMeta() && item.getItemMeta().hasDisplayName()) {
            return item.getItemMeta().getDisplayName();
        }
        return friendly(item.getType());
    }

    /** "IRON_INGOT" → "Iron Ingot"。 */
    public static String friendly(org.bukkit.Material mat) {
        String[] parts = mat.name().toLowerCase(java.util.Locale.ROOT).split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1)).append(' ');
        }
        return sb.toString().trim();
    }
}
