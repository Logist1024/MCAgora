package dev.mcagora;

import dev.mcagora.support.JavaSource;
import dev.mcagora.support.MessageTemplates;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "玩家可见文本"检查（人工进服实测暴露两类体验问题）：
 * 1）物品名写死英文（D-029）：商店/邮箱/市场界面与聊天提示直接拼 "Iron Ingot" 这类英文名，
 *    中文客户端也显示英文。约束：发往聊天的文案实参、GUI 按钮的显示名都不得引用英文名来源
 *    （ItemCodec.friendly / ItemCodec.nameOf / 落库的 item_name）——原版物品不写显示名，
 *    聊天提示用 ItemCodec.ItemName 交给客户端本地化。
 * 2）商店"出售物品？"按钮点击只关界面、不给任何提示（D-030）。约束：该分支必须发送
 *    shop.sell-hint，且该文案存在、无占位符。
 */
class PlayerFacingTextScanTest {

    /** 英文物品名的来源：材质转英文、落库快照名。 */
    private static final Pattern ENGLISH_NAME =
            Pattern.compile("ItemCodec\\.(friendly|nameOf)\\(|\\.itemName\\(\\)");

    /** 以 (…, key, args…) 直接渲染文案的方法。 */
    private static final Pattern DISPATCH = Pattern.compile(
            "\\.(send|sendPlain|sendFail|raw|broadcastToGuild|broadcastGuild|warnOnce)\\(");

    private static final Pattern BUTTON = Pattern.compile("MenuHolder\\.button\\(");

    private static final Path MAIN = Path.of("src", "main", "java");

    @Test
    void chatMessagesDoNotHardcodeEnglishItemNames() throws IOException {
        List<String> violations = new ArrayList<>();
        int checked = 0;
        for (Path f : javaSources()) {
            String src = Files.readString(f, StandardCharsets.UTF_8);
            Matcher m = DISPATCH.matcher(src);
            while (m.find()) {
                String args = JavaSource.argsText(src, m.end() - 1);
                checked++;
                Matcher e = ENGLISH_NAME.matcher(args);
                if (e.find()) {
                    violations.add(MAIN.relativize(f) + ":" + lineOf(src, m.start())
                            + " 文案实参里拼了英文物品名 " + e.group()
                            + "（应改用 ItemCodec.ItemName.of(...)）");
                }
            }
        }
        // 反向自检：扫描器确实读到了文案调用点
        assertTrue(checked > 200, "扫描器自检失败：应读到全部文案调用点，实际 " + checked);
        assertTrue(violations.isEmpty(),
                "以下文案调用点把物品名写死成英文（中文客户端显示 Bread/Iron Ingot）：" + violations);
    }

    @Test
    void guiButtonsKeepTheItemsOwnName() throws IOException {
        List<String> violations = new ArrayList<>();
        int checked = 0;
        try (Stream<Path> files = Files.walk(MAIN.resolve("dev/mcagora/gui"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String src = Files.readString(f, StandardCharsets.UTF_8);
                Matcher m = BUTTON.matcher(src);
                while (m.find()) {
                    checked++;
                    List<String> args = JavaSource.splitArgs(JavaSource.argsText(src, m.end() - 1));
                    if (args.size() != 5) {
                        violations.add(f.getFileName() + ":" + lineOf(src, m.start())
                                + " button 实参应为 5 个，实际 " + args.size());
                        continue;
                    }
                    Matcher e = ENGLISH_NAME.matcher(args.get(3));
                    if (e.find()) {
                        violations.add(f.getFileName() + ":" + lineOf(src, m.start())
                                + " 按钮显示名拼了英文物品名 " + e.group()
                                + "（原版物品应传 null，由客户端按本地语言显示）");
                    }
                }
            }
        }
        // 反向自检：扫描器确实读到了按钮调用点
        assertTrue(checked > 40, "扫描器自检失败：应读到全部按钮调用点，实际 " + checked);
        assertTrue(violations.isEmpty(), "以下 GUI 按钮把物品名写死成英文：" + violations);
    }

    @Test
    void shopSellHintButtonTellsHowToSell() throws IOException {
        String src = Files.readString(MAIN.resolve("dev/mcagora/gui/ShopGui.java"));
        int at = src.indexOf("case \"sellhint\"");
        assertTrue(at >= 0, "扫描器自检失败：ShopGui 应有 sellhint 分支");
        String branch = src.substring(at, src.indexOf("default", at));
        assertTrue(branch.contains("\"shop.sell-hint\""),
                "商店\"出售物品？\"按钮只关界面不给提示（应发送 shop.sell-hint）：" + branch.trim());
        assertEquals(0, MessageTemplates.placeholders("shop.sell-hint"),
                "shop.sell-hint 文案应存在且无占位符");
    }

    private static List<Path> javaSources() throws IOException {
        try (Stream<Path> s = Files.walk(MAIN)) {
            return s.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    private static int lineOf(String s, int pos) {
        return (int) s.substring(0, pos).lines().count() + 1;
    }
}
