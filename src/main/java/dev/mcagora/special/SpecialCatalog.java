package dev.mcagora.special;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 特殊物品目录（§6/§8.9，special-items.yml 配置驱动）：
 * 功能向 500~2000（耐久道具，右键使用带冷却）、消耗向 50~300/个（一次性）、
 * 收藏向 1000~5000（可全服限量）。身份 = PDC special_id + CustomModelData（资源包贴图）。
 */
public final class SpecialCatalog {

    public enum Category { FUNCTION, CONSUMABLE, COLLECTION }

    public record Entry(String id, String name, Category category, Material material,
                        int modelData, long priceCents, int limited,
                        int cooldownSeconds, String effect, List<String> lore) {


    }

    private final Map<String, Entry> byId = new LinkedHashMap<>();

    public SpecialCatalog(YamlConfiguration yaml) {
        ConfigurationSection items = yaml.getConfigurationSection("items");
        if (items == null) return;
        for (String id : items.getKeys(false)) {
            ConfigurationSection s = items.getConfigurationSection(id);
            if (s == null) continue;
            Material mat = Material.matchMaterial(s.getString("material", ""));
            if (mat == null) continue;
            Category cat;
            try {
                cat = Category.valueOf(s.getString("category", "FUNCTION"));
            } catch (IllegalArgumentException e) {
                cat = Category.FUNCTION;
            }
            long price;
            try {
                price = new BigDecimal(s.getString("price", "0"))
                        .setScale(2, java.math.RoundingMode.HALF_UP).movePointRight(2).longValueExact();
            } catch (Exception e) {
                continue;
            }
            List<String> lore = s.getStringList("lore");
            byId.put(id, new Entry(id, s.getString("name", id), cat, mat,
                    s.getInt("model-data", 20261000),
                    price, s.getInt("limited", 0),
                    s.getInt("cooldown-seconds", 0),
                    s.getString("effect", "NONE"), lore));
        }
    }

    public Entry entry(String id) {
        return byId.get(id);
    }

    public List<Entry> all() {
        return new ArrayList<>(byId.values());
    }

    public List<Entry> byCategory(Category cat) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : byId.values()) {
            if (e.category() == cat) out.add(e);
        }
        return out;
    }

    public boolean isEmpty() {
        return byId.isEmpty();
    }
}
