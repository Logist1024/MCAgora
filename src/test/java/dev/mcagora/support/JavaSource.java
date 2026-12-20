package dev.mcagora.support;

import java.util.ArrayList;
import java.util.List;

/**
 * 测试辅助：从 Java 源码文本里按括号配对取出实参列表（跳过字符串/字符/行注释与嵌套括号）。
 */
public final class JavaSource {

    private JavaSource() {}

    /** open 处为 "("；返回到配对 ")" 为止的实参列表原文（不含两端括号）。 */
    public static String argsText(String src, int open) {
        int depth = 0;
        for (int j = open + 1; j < src.length(); j++) {
            char c = src.charAt(j);
            if (c == '"' || c == '\'') {
                j = endOfQuoted(src, j);
            } else if (c == '/' && j + 1 < src.length() && src.charAt(j + 1) == '/') {
                while (j < src.length() && src.charAt(j) != '\n') j++;
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) return src.substring(open + 1, j);
                depth--;
            }
        }
        return src.substring(open + 1);
    }

    /** 按顶层逗号切分实参（每项去首尾空白）；空实参列表返回空列表。 */
    public static List<String> splitArgs(String args) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int j = 0; j < args.length(); j++) {
            char c = args.charAt(j);
            if (c == '"' || c == '\'') {
                j = endOfQuoted(args, j);
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                out.add(args.substring(start, j).trim());
                start = j + 1;
            }
        }
        String last = args.substring(start).trim();
        if (!last.isEmpty() || !out.isEmpty()) out.add(last);
        return out;
    }

    private static int endOfQuoted(String s, int open) {
        char quote = s.charAt(open);
        int j = open + 1;
        while (j < s.length() && s.charAt(j) != quote) {
            if (s.charAt(j) == '\\') j++;
            j++;
        }
        return j;
    }
}
