package dev.mcagora.special;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import dev.mcagora.util.Money;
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
        if (items == null) throw new IllegalStateException("special-items.yml items 缺失，拒绝加载");
        for (String id : items.getKeys(false)) {
            String path = "special-items.yml items." + id;
            ConfigurationSection s = items.getConfigurationSection(id);
            if (s == null) throw new IllegalStateException(path + " 不是物品配置，拒绝加载");
            Material mat = Material.matchMaterial(s.getString("material", ""));
            if (mat == null || mat == Material.AIR) throw new IllegalStateException(path + ".material 无效，拒绝加载");
            Category cat;
            try {
                cat = Category.valueOf(s.getString("category", "FUNCTION"));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(path + ".category 无效，拒绝加载");
            }
            long price;
            try {
                price = Money.parseCents(s.getString("price", "0"));
                if (price <= 0 || price > Long.MAX_VALUE / 512) throw new NumberFormatException();
            } catch (NumberFormatException e) {
                throw new IllegalStateException(path + ".price 需为正数且最多两位小数，整单不得溢出，拒绝加载");
            }
            if (s.contains("limited") && (!s.isInt("limited") || s.getInt("limited") < 0)) {
                throw new IllegalStateException(path + ".limited 须为非负整数，拒绝加载");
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
