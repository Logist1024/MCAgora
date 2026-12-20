package dev.mcagora;

import dev.mcagora.market.ItemCodec;
import dev.mcagora.market.ItemNames;
import dev.mcagora.shop.ShopCatalog;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网页端物品中文名（D-036）：网页控制台拿不到客户端语言，原先显示的是英文材质名
 * （"Iron Ingot"）。约束：对照表覆盖商店全部商品；落库的英文快照名可反查成中文；
 * 自定义名原样返回；网页接口不再输出英文材质名。游戏内的物品名不读这张表（D-029）。
 */
class ItemNamesTest {

    private static ItemNames bundled() {
        return ItemNames.load(Path.of("src", "main", "resources", "item-names.yml").toFile());
    }

    @Test
    void commonItemsHaveOfficialChineseNames() {
        ItemNames names = bundled();
        assertEquals("铁锭", names.of(Material.IRON_INGOT));
        assertEquals("面包", names.of(Material.BREAD));
        assertEquals("钻石", names.of(Material.DIAMOND));
        assertEquals("圆石", names.of(Material.COBBLESTONE));
        assertEquals("金粒", names.of(Material.GOLD_NUGGET));
        assertEquals("熟猪排", names.of(Material.COOKED_PORKCHOP));
        assertEquals("下界石英", names.of(Material.QUARTZ));
        assertEquals("附魔之瓶", names.of(Material.EXPERIENCE_BOTTLE));
        // 物品译名优先于方块译名：背包里的小麦是"小麦"，不是作物方块"小麦植株"
        assertEquals("小麦", names.of(Material.WHEAT));
    }

    @Test
    void everyShopItemHasAChineseName() throws Exception {
        ItemNames names = bundled();
        YamlConfiguration shop = new YamlConfiguration();
        shop.load(Path.of("src", "main", "resources", "shop.yml").toFile());
        List<String> english = new ArrayList<>();
        int count = 0;
        for (ShopCatalog.Entry e : new ShopCatalog(shop).all()) {
            count++;
            if (names.of(e.material()).equals(ItemCodec.friendly(e.material()))) english.add(e.material().name());
        }
        assertTrue(count >= 40, "商店商品数异常：" + count);
        assertTrue(english.isEmpty(), "商店商品缺中文名：" + english);
    }

    @Test
    void tableCoversNearlyAllMaterials() {
        ItemNames names = bundled();
        assertTrue(names.size() >= 1600, "对照表条数异常：" + names.size());
        List<String> missing = new ArrayList<>();
        for (Material m : Material.values()) {
            if (m.name().startsWith("LEGACY_") || m.name().endsWith("_AIR")) continue;
            if (names.of(m).equals(ItemCodec.friendly(m))) missing.add(m.name());
        }
        // 官方语言文件里没有墙壁旗帜的译名，只有这些回落英文名
        assertTrue(missing.size() <= 20, "缺中文名的材质过多：" + missing);
        assertTrue(missing.stream().allMatch(n -> n.endsWith("_WALL_BANNER")),
                "不该缺中文名的材质：" + missing);
    }

    @Test
    void storedNamesResolveToChinese() {
        ItemNames names = bundled();
        // 落库快照名（原版物品为英文）→ 中文
        assertEquals("铁锭", names.ofStored("Iron Ingot"));
        assertEquals("附魔之瓶", names.ofStored("Experience Bottle"));
        assertEquals("铁锭", names.ofStored("§6Iron Ingot"), "带色英文快照名也先去色再反查");
        // 自定义名（特殊物品等）原样返回，去掉颜色代码
        assertEquals("爆裂剑", names.ofStored("§6爆裂剑"));
        assertEquals("回城卷轴", names.ofStored("&d回城卷轴"));
        // 不认识的名字不乱改
        assertEquals("Some Custom Item", names.ofStored("Some Custom Item"));
        assertEquals("", names.ofStored(null));
    }

    @Test
    void webOutputsChineseNames() throws IOException {
        String web = Files.readString(Path.of(
                "src", "main", "java", "dev", "mcagora", "web", "PluginWebApi.java"));
        // 商店目录
        assertTrue(web.contains("o.addProperty(\"name\", plugin.itemNames().of(e.material()))"),
                "网页商店目录应输出中文名");
        // 我的挂单 + 市场列表
        assertEquals(2, web.split("plugin\\.itemNames\\(\\)\\.ofStored\\(v\\.itemName\\(\\)\\)", -1).length - 1,
                "我的挂单与市场列表应各输出一次中文名");
        assertFalse(web.contains("addProperty(\"item\", v.itemName())"), "挂单仍输出英文快照名");
        assertFalse(web.contains("addProperty(\"name\", ItemCodec.friendly("), "商店仍输出英文名");
    }
}
