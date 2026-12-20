package dev.mcagora;

import dev.mcagora.support.MessageTemplates;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "文案参数对位"检查（人工进服实测暴露：/balance 显示"余额：balance 金币"、领地通知占位符错位）：
 * messages.yml 的占位符按出现顺序用实参依次填充（键名仅作文档说明），因此每个调用点的实参个数
 * 必须等于模板占位符个数——多一个会占掉首个占位符，少一个会留下未替换的 %xxx% 或整体错位。
 * 扫描 messages().send/sendPlain/raw、Result.fail 及按同契约转发的辅助方法
 * （broadcastToGuild/broadcastGuild/warnOnce）的字面量键调用点；三元表达式里的首个键、
 * 作为参数往下传的键（如 Ledger.withdraw 的 failCode，实参在服务层补齐）不在静态可判范围，由人工实测覆盖。
 */
class MessageArgsScanTest {

    /** 以 (…, key, args...) 直接渲染文案的方法；键出现在其它方法的实参里属于"往下传"，不判定。 */
    private static final java.util.Set<String> DISPATCHERS = java.util.Set.of(
            "send", "sendPlain", "raw", "fail", "broadcastToGuild", "broadcastGuild", "warnOnce");

    private static final Pattern LITERAL = Pattern.compile("\"([a-z-]+\\.[a-z0-9-]+)\"");

    @Test
    void messageArgsMatchPlaceholders() throws IOException {
        Path main = Path.of("src", "main");
        assertTrue(Files.isDirectory(main.resolve("java")), "需在项目根目录运行（mvn test）");

        Map<String, Integer> placeholders = MessageTemplates.placeholderCounts();
        assertTrue(placeholders.size() > 150,
                "模板解析自检失败：应读到全部文案键，实际 " + placeholders.size());

        List<Path> files = new ArrayList<>();
        try (Stream<Path> s = Files.walk(main.resolve("java"))) {
            s.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
        }
        List<String> violations = new ArrayList<>();
        int checked = 0;
        for (Path f : files) {
            String src = Files.readString(f, StandardCharsets.UTF_8);
            Matcher m = LITERAL.matcher(src);
            while (m.find()) {
                Integer want = placeholders.get(m.group(1));
                if (want == null) continue;
                int i = skipWs(src, m.end());
                char next = i < src.length() ? src.charAt(i) : ' ';
                // 只判定"键后紧跟 , 或 )"且位于文案分发方法实参里的调用点；其它方法里的键是往下传的
                if (next != ',' && next != ')') continue;
                String call = callName(src, m.start());
                if (!DISPATCHERS.contains(call)) continue;
                int got = countArgs(src, i);
                checked++;
                if (got != want) {
                    violations.add(main.relativize(f) + ":" + lineOf(src, m.start())
                            + " " + call + "(" + m.group(1) + ")"
                            + " 占位符=" + want + " 实参=" + got);
                }
            }
        }
        // 反向自检：扫描器确实读到了调用点
        assertTrue(checked > 200, "扫描器自检失败：应检查到全部字面量键调用点，实际 " + checked);
        assertTrue(violations.isEmpty(),
                "以下文案调用点的实参个数与模板占位符个数不一致（按顺序填充会错位/残留 %xxx%）：" + violations);
    }

    private static int lineOf(String s, int pos) {
        return (int) s.substring(0, pos).lines().count() + 1;
    }

    private static int skipWs(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    /** 键所在实参列表的方法名（向前回溯到最近的未闭合 "("，取其前的标识符）。 */
    private static String callName(String s, int pos) {
        int i = pos - 1;
        while (i >= 0 && Character.isWhitespace(s.charAt(i))) i--;
        if (i < 0) return "?";
        if (s.charAt(i) == '(') return identBefore(s, i);
        int depth = 0;
        for (int j = i; j >= 0; j--) {
            char d = s.charAt(j);
            if (d == ')') {
                depth++;
            } else if (d == '(') {
                if (depth == 0) return identBefore(s, j);
                depth--;
            }
        }
        return "?";
    }

    private static String identBefore(String s, int open) {
        int j = open - 1;
        while (j >= 0 && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j--;
        return s.substring(j + 1, open);
    }

    /** 从位置 i 起到调用右括号为止，顶层逗号分隔的实参个数（跳过字符串/字符/注释与嵌套括号）。 */
    private static int countArgs(String s, int i) {
        if (s.charAt(i) == ')') return 0;
        int depth = 0, commas = 0;
        for (int j = i; j < s.length(); j++) {
            char c = s.charAt(j);
            if (c == '"') {
                j++;
                while (j < s.length() && s.charAt(j) != '"') {
                    if (s.charAt(j) == '\\') j++;
                    j++;
                }
            } else if (c == '\'') {
                j++;
                while (j < s.length() && s.charAt(j) != '\'') {
                    if (s.charAt(j) == '\\') j++;
                    j++;
                }
            } else if (c == '/' && j + 1 < s.length() && s.charAt(j + 1) == '/') {
                while (j < s.length() && s.charAt(j) != '\n') j++;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) return commas;
                depth--;
            } else if (c == ',' && depth == 0) {
                commas++;
            }
        }
        return commas;
    }
}
