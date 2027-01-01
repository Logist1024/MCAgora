package dev.mcagora.shop;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import dev.mcagora.util.Money;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 系统商店目录（shop.yml）：分类 → 物品（买价必填；卖价可覆盖；可标记不可卖）。
 * 默认目录见 resources/shop.yml（§8.4 四个示例原样保留：面包 5/3、铁锭 20/12、
 * 钻石 200/120、圆石 1/不可卖）；未覆盖卖价的物品按 sell-rate 60% 计算。
 */
public final class ShopCatalog {

    public record Entry(Material material, String category, long buyCents,
                        Long sellCentsOverride, boolean sellable) {

        /** 实际收购价：覆盖优先，否则 60% 规则；不可卖返回 0。 */
        public long sellCents(double rate) {
            if (!sellable) return 0;
            return sellCentsOverride != null ? sellCentsOverride : ShopMath.sellCents(buyCents, rate);
        }
    }

    private final Map<String, Entry> byMaterial = new LinkedHashMap<>();
    private final List<String> categoryOrder;

    public ShopCatalog(YamlConfiguration yaml) {
        this.categoryOrder = yaml.getConfigurationSection("categories") == null
                ? List.of() : List.copyOf(yaml.getConfigurationSection("categories").getKeys(false));
        ConfigurationSection cats = yaml.getConfigurationSection("categories");
        if (cats == null) throw new IllegalStateException("shop.yml categories 缺失，拒绝加载");
        for (String cat : categoryOrder) {
            List<Map<?, ?>> items = cats.getMapList(cat);
            int index = 0;
            for (Map<?, ?> item : items) {
                String key = "shop.yml categories." + cat + "[" + index++ + "].";
                Object matObj = item.get("material");
                Material mat = matObj == null ? null : Material.matchMaterial(String.valueOf(matObj));
                if (mat == null || mat == Material.AIR || byMaterial.containsKey(mat.name())) {
                    throw new IllegalStateException(key + "material 无效或重复，拒绝加载");
                }
                long buy = price(item.get("buy"), key + "buy");
                Long sellOverride = null;
                boolean sellable = true;
                Object sell = item.get("sell");
                if (sell != null) {
                    String s = String.valueOf(sell);
                    if (s.equalsIgnoreCase("none") || s.equalsIgnoreCase("false")) {
                        sellable = false;
                    } else {
                        sellOverride = price(s, key + "sell");
                        if (sellOverride > buy) throw new IllegalStateException(key + "sell 高于买价，拒绝加载");
                    }
                }
                byMaterial.put(mat.name(), new Entry(mat, cat, buy, sellOverride, sellable));
            }
        }
    }

    public Entry entry(Material material) {
        return byMaterial.get(material.name());
    }

    public List<String> categories() {
        return categoryOrder;
    }

    public List<Entry> entriesOf(String category) {
        List<Entry> out = new java.util.ArrayList<>();
        for (String cat : categoryOrder) {
            if (!cat.equals(category)) continue;
            for (Entry e : byMaterial.values()) {
                if (cat.equals(e.category())) out.add(e);
            }
        }
        return out;
    }

    public java.util.Collection<Entry> all() {
        return byMaterial.values();
    }

    private static long price(Object value, String field) {
        try {
            long cents = Money.parseCents(String.valueOf(value));
            if (cents > 0 && cents <= Long.MAX_VALUE / 512) return cents;
        } catch (NumberFormatException ignored) {
            // 只报告字段，不回显原始配置。
        }
        throw new IllegalStateException(field + " 需为正数且最多两位小数，整单不得溢出，拒绝加载");
    }
}
