package dev.mcagora.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 测试辅助：读取 src/main/resources/messages.yml，返回 文案键 → 模板原文
 * （仅两级 section.key 的单行叶子；占位符按出现顺序用实参依次填充）。
 */
public final class MessageTemplates {

    private static final Pattern TOP = Pattern.compile("^([a-z-]+):\\s*$");
    private static final Pattern LEAF = Pattern.compile("^  ([a-z0-9-]+):\\s*(.*)$");
    private static final Pattern PLACEHOLDER = Pattern.compile("%[^%]+%");

    private MessageTemplates() {}

    /** 文案键 → 占位符个数。 */
    public static Map<String, Integer> placeholderCounts() throws IOException {
        Map<String, Integer> counts = new HashMap<>();
        templates().forEach((key, tpl) -> {
            int n = 0;
            Matcher p = PLACEHOLDER.matcher(tpl);
            while (p.find()) n++;
            counts.put(key, n);
        });
        return counts;
    }

    /** 模板占位符个数；键不存在返回 -1。 */
    public static int placeholders(String key) throws IOException {
        Integer n = placeholderCounts().get(key);
        return n == null ? -1 : n;
    }

    /** 模板原文（& 颜色代码、占位符未替换）；键不存在返回 null。 */
    public static String template(String key) throws IOException {
        return templates().get(key);
    }

    private static Map<String, String> templates() throws IOException {
        Path file = Path.of("src", "main", "resources", "messages.yml");
        if (!Files.isRegularFile(file)) {
            throw new IOException("需在项目根目录运行（mvn test）：" + file.toAbsolutePath());
        }
        Map<String, String> out = new HashMap<>();
        String top = null;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            Matcher t = TOP.matcher(line);
            if (t.matches()) {
                top = t.group(1);
                continue;
            }
            Matcher l = LEAF.matcher(line);
            if (l.matches() && top != null) {
                String value = l.group(2).trim();
                if (value.length() >= 2 && isQuote(value.charAt(0))
                        && value.charAt(value.length() - 1) == value.charAt(0)) {
                    value = value.substring(1, value.length() - 1);
                }
                out.put(top + "." + l.group(1), value);
            }
        }
        return out;
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'';
    }
}
