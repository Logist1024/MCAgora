package dev.mcagora.market;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 物品中文显示名（D-036）：网页控制台等拿不到客户端语言的地方用它显示中文名。
 * 游戏内的物品名不读这张表——由客户端按玩家自己的语言显示（D-029）。
 * 数据来自 item-names.yml（数据目录优先；加载时先由 ConfigSync 补齐新版本新增的材质）。
 * 表里没有的材质回落为英文名；落库快照名（原版物品为英文）经"英文名→材质"反查转成中文，
 * 自定义名原样返回（去掉颜色代码）。构造后只读，HTTP 线程可安全使用。
 */
public final class ItemNames {

    private final Map<String, String> byMaterial;
    private final Map<String, String> byEnglish;

    public ItemNames(Map<String, String> names) {
        Map<String, String> materials = new HashMap<>();
        names.forEach((k, v) -> materials.put(k.toUpperCase(Locale.ROOT), v));
        this.byMaterial = Map.copyOf(materials);
        Map<String, String> english = new HashMap<>();
        for (Material m : Material.values()) {
            String zh = byMaterial.get(m.name());
            if (zh != null) english.put(ItemCodec.friendly(m), zh);
        }
        this.byEnglish = Map.copyOf(english);
    }

    /** 材质的显示名；表里没有则回落英文名。 */
    public String of(Material mat) {
        String zh = byMaterial.get(mat.name());
        return zh != null ? zh : ItemCodec.friendly(mat);
    }

    /** 落库快照名：原版物品的英文名转成中文；自定义名/未知名称原样返回（去掉颜色代码）。 */
    public String ofStored(String storedName) {
        if (storedName == null) return "";
        String plain = stripColor(storedName);
        String zh = byEnglish.get(plain);
        return zh != null ? zh : plain;
    }

    /** 对照表条数。 */
    public int size() {
        return byMaterial.size();
    }

    /** 从数据目录读取 item-names.yml 的 names 段。 */
    public static ItemNames load(File file) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        Map<String, String> names = new HashMap<>();
        var section = yaml.getConfigurationSection("names");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String v = section.getString(key);
                if (v != null && !v.isBlank()) names.put(key, v);
            }
        }
        return new ItemNames(names);
    }

    static String stripColor(String s) {
        return s.replaceAll("[§&][0-9a-fk-orx]", "");
    }
}
