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
 *
 * <p><b>数量契约（2026-12-24 修复物品复制）：</b>{@link #encode} 永远只编码
 * <b>单个</b>物品（amount=1）；数量由投递/挂单记录的 {@code quantity} 单独表示。
 * 旧版本曾把 amount=qty 的整组物品写进 bytes 又同时记 quantity=qty，导致投递时
 * 按数量循环、每次发整组（数量平方复制）。{@link DeliveryFlow} 另做单件归一化，
 * 兼容旧库中已存在的 bytes。</p>
 */
public final class ItemCodec {

    private static final NamespacedKey[] PDC_KEYS = {
            new NamespacedKey("mcagora", "coin_face"),
            new NamespacedKey("mcagora", "special_id")
    };

    private ItemCodec() {}

    /** 主线程调用。 */
    public static byte[] encode(Plugin plugin, ItemStack item) {
        // 序列化只保留单件模板；数量走 quantity 字段（见类注释的数量契约）。
        ItemStack unit = item.clone();
        unit.setAmount(1);
        item = unit;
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

    /** 物品展示名（落库快照/网页列表用；玩家可见的名字用 {@link ItemName}）。 */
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

    /**
     * 玩家可见物品名（D-029）：有自定义名用原文；原版物品不写死名字，交由客户端按本地语言渲染
     * （translationKey）。text 始终是可用于控制台/落库的纯文本。
     */
    public record ItemName(String text, String translationKey) {

        /** 物品实例：自定义名优先，否则按本地化键交给客户端。 */
        public static ItemName of(ItemStack item) {
            if (item.hasItemMeta()) {
                ItemMeta meta = item.getItemMeta();
                if (meta.hasDisplayName()) return new ItemName(meta.getDisplayName(), null);
                if (meta.hasItemName()) return new ItemName(meta.getItemName(), null);
            }
            return new ItemName(friendly(item.getType()), item.getTranslationKey());
        }

        /** 按材质（商店目录商品）：原版物品，按本地化键交给客户端。 */
        public static ItemName of(org.bukkit.Material mat) {
            return new ItemName(friendly(mat), mat.getTranslationKey());
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
