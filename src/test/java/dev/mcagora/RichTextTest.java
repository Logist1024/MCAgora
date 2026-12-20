package dev.mcagora;

import dev.mcagora.support.MessageTemplates;
import dev.mcagora.util.RichText;
import org.bukkit.ChatColor;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 富文本拆分回归（人工进服实测暴露：商店/邮箱/市场的物品名写死为英文 "Bread"/"Iron Ingot"，
 * 中文客户端也显示英文；D-029 改为发翻译键交给客户端本地化，一句话因此要切成三段组装）。
 * 约束：只在物品名占位符处切分；其余实参仍按顺序各填各的；切口两侧颜色/格式连续，
 * 拼起来与不切分的 legacy 文本渲染一致。
 */
class RichTextTest {

    private static final String PREFIX = "§8[§6McAgora§8] §r";
    private static final Pattern PLACEHOLDER = Pattern.compile("%[^%]+%");

    @Test
    void splitsAtTheNameAndFillsTheOtherArgsOnTheirOwnSide() {
        RichText.Parts p = RichText.split(
                "§a已购买 %qty% × %item%，支付 §e%amount%§a，物品已放入背包（满则进邮箱）。",
                PREFIX, 1, 16, "面包", "320.00");
        assertEquals(PREFIX + "§a已购买 16 × ", p.before());
        assertEquals("a", p.atName().color());
        assertEquals("§a，支付 §e320.00§a，物品已放入背包（满则进邮箱）。", p.after());
    }

    @Test
    void nameAtTheStartFollowsTheTemplatesColor() {
        RichText.Parts p = RichText.split("§c%item% 不可出售给商店。", PREFIX, 0, "圆石");
        assertEquals(PREFIX + "§c", p.before());
        assertEquals("c", p.atName().color());
        assertEquals("§c 不可出售给商店。", p.after());
    }

    @Test
    void formatsCarryAcrossTheCutUntilReset() {
        RichText.Parts p = RichText.split("§6§l§o名字 %item% §r之后", PREFIX, 0, "x");
        assertEquals("6", p.atName().color());
        assertTrue(p.atName().bold());
        assertTrue(p.atName().italic());
        assertEquals("§6§l§o §r之后", p.after());

        // 颜色代码只换色，不重置加粗/斜体等格式（与客户端 legacy 解析一致）
        RichText.Style s = RichText.styleAt("§l§a文本§c更多");
        assertEquals("c", s.color());
        assertTrue(s.bold());
        assertFalse(s.italic());
    }

    @Test
    void hexColorCarriesAcrossTheCut() {
        RichText.Parts p = RichText.split("§x§1§2§A§b§C§d名 %item% 后", PREFIX, 0, "x");
        assertEquals("#12abcd", p.atName().color());
        assertEquals("§x§1§2§a§b§c§d 后", p.after());
    }

    @Test
    void noStyleGivesEmptyCarry() {
        assertEquals("", RichText.styleAt("").codes());
        assertEquals("", RichText.styleAt("§r纯文本").codes());
        // §r 之前设置的颜色/格式不再带到切口
        assertEquals("", RichText.styleAt("§c§l§r纯文本").codes());
        RichText.Parts reset = RichText.split("§c前段 §r中段 %item% 后段", PREFIX, 0, "x");
        assertEquals(PREFIX + "§c前段 §r中段 ", reset.before());
        assertEquals("", reset.atName().codes());
        assertEquals(" 后段", reset.after());

        RichText.Parts p = RichText.split("买了 %item%", "", 0, "x");
        assertEquals("买了 ", p.before());
        assertEquals("", p.atName().codes());
        assertEquals("", p.after());
    }

    @Test
    void fillKeepsTheMessageRenderingContract() {
        // 每个实参替换当前剩余的首个占位符；多余的实参被忽略；null 实参按空串
        assertEquals("§ax-%b%", RichText.fill("§a%a%-%b%", new Object[]{"x"}, 0, 1));
        assertEquals("§ax-y", RichText.fill("§a%a%-%b%", new Object[]{"x", "y", "z"}, 0, 3));
        assertEquals("§a-%b%", RichText.fill("§a%a%-%b%", new Object[]{null}, 0, 1));
    }

    @Test
    void fillNeverRescansInsertedValues() {
        // 玩家把自定义物品名取成 "%amount%"：它只能作为文本插入，不能被后续实参替换
        assertEquals("%amount% 64",
                RichText.fill("%item% %qty%", new Object[]{"%amount%", "64"}, 0, 2));
        // 正则替换的特殊字符同样按字面量处理
        assertEquals("$1 \\", RichText.fill("%a% %b%", new Object[]{"$1", "\\"}, 0, 2));
    }

    @Test
    void missingPlaceholderFallsBackToPlainFill() {
        RichText.Parts p = RichText.split("§a只有 %a%", PREFIX, 1, "x", "面包");
        assertEquals(PREFIX + "§a只有 x", p.before());
        assertEquals("", p.after());
        assertFalse(p.cut(), "没有物品名占位符时必须标记回退，否则会重复显示名字");
    }

    @Test
    void rejoinedPartsRenderExactlyLikeTheLegacyLine() throws IOException {
        // (文案键, 物品名是第几个占位符, 各占位符的示例实参)
        String[][] cases = {
                {"shop.buy-ok", "1", "16", "面包", "320.00"},
                {"shop.not-sellable", "0", "圆石"},
                {"shop.none-to-sell", "0", "金粒"},
                {"shop.sell-ok", "1", "16", "铁锭", "192.00", "7077.00"},
                {"mail.overflow-notice", "1", "1", "面包"},
                {"mail.claim-ok", "0", "面包", "1"},
                {"market.list-prompt", "0", "铁锭", "64"},
                {"market.list-ok", "0", "铁锭", "64", "25.00", "1600.00"},
        };
        for (String[] c : cases) {
            assertItemPlaceholderAt(c[0], Integer.parseInt(c[1]));
            assertSameAsLegacy(c[0], Integer.parseInt(c[1]), java.util.Arrays.copyOfRange(c, 2, c.length));
        }
    }

    /** 物品名必须是模板里的第 index 个占位符（模板改了顺序要同步调用点）。 */
    private static void assertItemPlaceholderAt(String key, int index) throws IOException {
        String tpl = MessageTemplates.template(key);
        assertNotNull(tpl, "模板缺失：" + key);
        Matcher m = PLACEHOLDER.matcher(tpl);
        String found = null;
        for (int seen = 0; m.find(); seen++) {
            if (seen == index) {
                found = m.group();
                break;
            }
        }
        assertEquals("%item%", found, key + " 的第 " + index + " 个占位符应是物品名");
    }

    private static void assertSameAsLegacy(String key, int nameIndex, String... args) {
        String tpl = ChatColor.translateAlternateColorCodes('&', templateOf(key));
        // 不切分的 legacy 渲染（物品名当普通文本填入）
        String plain = ChatColor.translateAlternateColorCodes('&',
                RichText.fill(PREFIX + tpl, args, 0, args.length));
        RichText.Parts p = RichText.split(tpl, PREFIX, nameIndex, (Object[]) args);
        String name = args[nameIndex];
        int at = p.before().length();
        assertTrue(plain.startsWith(p.before()), key + "：名字前的文本不一致");
        assertEquals(name, plain.substring(at, at + name.length()), key + "：物品名的位置不一致");
        assertTrue(plain.endsWith(p.after().substring(p.atName().codes().length())),
                key + "：名字后的文本不一致");
        assertEquals(plain.length() + p.atName().codes().length(),
                p.before().length() + name.length() + p.after().length(), key + "：总长度不一致");
    }

    private static String templateOf(String key) {
        try {
            return MessageTemplates.template(key);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
