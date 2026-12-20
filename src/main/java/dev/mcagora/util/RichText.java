package dev.mcagora.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 富文本拆分（纯逻辑，便于测试；D-029）：文案里的某个占位符要交给客户端本地化渲染
 * （原版物品名）时，整句无法再用一个 legacy 字符串发出，需切成"名字前 | 名字 | 名字后"
 * 三段分别组装。名字与名字后的文本补回切口处生效的颜色/格式，视觉上与不切分的 legacy 字符串一致。
 * 输入输出均为 § 代码文本（& 由 Messages 先行转换）。
 */
public final class RichText {

    private static final Pattern PLACEHOLDER = Pattern.compile("%[^%]+%");
    private static final String COLORS = "0123456789abcdef";

    private RichText() {}

    /** 切口处生效的格式：color 为单字符（"a"）、十六进制（"#rrggbb"）或 null（沿用默认色）。 */
    public record Style(String color, boolean bold, boolean italic, boolean underlined,
                        boolean struck, boolean obfuscated) {

        public static final Style EMPTY = new Style(null, false, false, false, false, false);

        /** 等价的 legacy 代码串（无格式时为空串），前置于后续文本即可恢复样式。 */
        public String codes() {
            StringBuilder sb = new StringBuilder();
            if (color != null) {
                if (color.length() == 1) {
                    sb.append('§').append(color);
                } else {
                    sb.append("§x");
                    for (char c : color.substring(1).toCharArray()) sb.append('§').append(c);
                }
            }
            if (bold) sb.append("§l");
            if (italic) sb.append("§o");
            if (underlined) sb.append("§n");
            if (struck) sb.append("§m");
            if (obfuscated) sb.append("§k");
            return sb.toString();
        }
    }

    /**
     * 三段：before/after 为最终 legacy 文本（after 已补回切口样式）；atName 用于给名字本身上同样的样式。
     * cut=false 表示模板里没有该名字的占位符（退化为整句普通填充），调用方不能再追加翻译组件。
     */
    public record Parts(String before, Style atName, String after, boolean cut) {

        public Parts(String before, Style atName, String after) {
            this(before, atName, after, false);
        }
    }

    /**
     * 按顺序填充实参（文案渲染契约：每个实参替换当前剩余的首个占位符；没有占位符即停）。
     * 只填充 args[from, to)。
     */
    public static String fill(String template, Object[] args, int from, int to) {
        // 单次扫描原始模板：实参里若含 "%xxx%"（玩家自定义名常这么取），
        // 绝不能被后续实参再次当成占位符替换；quoteReplacement 同时保护 $ 与 \。
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuffer out = new StringBuffer();
        int i = from;
        while (i < to && i < args.length && m.find()) {
            String value = args[i] == null ? "" : String.valueOf(args[i]);
            m.appendReplacement(out, Matcher.quoteReplacement(value));
            i++;
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * 把文案在第 nameIndex 个占位符处切开（该占位符由客户端本地化渲染，不在此填充）；
     * 其余实参仍按顺序各填各的一侧。没有该占位符时退化为整句照常填充（与 {@link #fill} 一致）。
     */
    public static Parts split(String template, String prefix, int nameIndex, Object... args) {
        int cutFrom = -1;
        int cutTo = -1;
        Matcher m = PLACEHOLDER.matcher(template);
        for (int seen = 0; m.find(); seen++) {
            if (seen == nameIndex) {
                cutFrom = m.start();
                cutTo = m.end();
                break;
            }
        }
        if (cutFrom < 0) {
            return new Parts(fill(prefix + template, args, 0, args.length), Style.EMPTY, "");
        }
        String before = fill(prefix + template.substring(0, cutFrom), args, 0, nameIndex);
        String after = fill(template.substring(cutTo), args, nameIndex + 1, args.length);
        Style style = styleAt(before);
        return new Parts(before, style, style.codes() + after, true);
    }

    /** legacy 文本末尾仍生效的格式（颜色代码只换色不重置格式，§r 全部重置——与客户端一致）。 */
    public static Style styleAt(String text) {
        String color = null;
        boolean bold = false;
        boolean italic = false;
        boolean underlined = false;
        boolean struck = false;
        boolean obfuscated = false;
        for (int i = 0; i + 1 < text.length(); i++) {
            if (text.charAt(i) != '§') continue;
            char c = Character.toLowerCase(text.charAt(i + 1));
            i++;
            switch (c) {
                case 'r' -> {
                    color = null;
                    bold = italic = underlined = struck = obfuscated = false;
                }
                case 'x' -> {
                    // §x§a§b§c§d§e§f 十六进制色
                    String hex = hexAt(text, i);
                    if (hex != null) {
                        color = hex;
                        i += 12;
                    }
                }
                case 'l' -> bold = true;
                case 'o' -> italic = true;
                case 'n' -> underlined = true;
                case 'm' -> struck = true;
                case 'k' -> obfuscated = true;
                default -> {
                    if (COLORS.indexOf(c) >= 0) color = String.valueOf(c);
                }
            }
        }
        return new Style(color, bold, italic, underlined, struck, obfuscated);
    }

    /** xAt 指向 "x" 代码字符；其后应是 6 组 "§十六进制位"。 */
    private static String hexAt(String text, int xAt) {
        StringBuilder hex = new StringBuilder("#");
        for (int k = 1; k <= 12; k += 2) {
            if (xAt + k + 1 >= text.length() || text.charAt(xAt + k) != '§') return null;
            char d = Character.toLowerCase(text.charAt(xAt + k + 1));
            if (COLORS.indexOf(d) < 0) return null;
            hex.append(d);
        }
        return hex.toString();
    }
}
