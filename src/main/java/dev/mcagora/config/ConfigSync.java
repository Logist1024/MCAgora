package dev.mcagora.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 配置文件补写（D-037）：老版本用户的配置文件缺新键时，原先只是静默用 jar 内默认值，
 * 用户在自己文件里看不到新配置项。加载时把缺失的键按默认值补写进用户文件。
 * 约束：已有的键一律不动（用户改过的值保留）；缺失的键连同默认文件里它的说明一起补上；
 * 用户文件原有的注释原样带过去；没有缺失键时不碰文件；改写前留一份 .bak。
 */
public final class ConfigSync {

    private ConfigSync() {}

    /**
     * 把 defaultsYaml 里有、用户文件里没有的键补写进 userFile。
     *
     * @return 本次补写的键路径（空 = 文件已是最新，未改动文件）
     */
    public static List<String> mergeMissing(File userFile, String defaultsYaml) throws IOException {
        // 用户文件语法有问题时整份不碰（原来的行为也是照常用默认值跑），避免把用户的文件覆盖成默认文件
        YamlConfiguration user = new YamlConfiguration();
        if (userFile.exists()) {
            try {
                user.load(userFile);
            } catch (InvalidConfigurationException e) {
                throw new IOException("用户配置文件语法有误，未做任何改动", e);
            }
        }
        YamlConfiguration defaults = new YamlConfiguration();
        try {
            defaults.loadFromString(defaultsYaml);
        } catch (InvalidConfigurationException e) {
            throw new IOException("内置默认配置解析失败", e);
        }
        List<String> added = new ArrayList<>();
        Set<String> sectionsCreated = new HashSet<>();
        for (String path : leafPaths(defaults, "")) {
            if (user.contains(path) || defaults.get(path) == null) continue;
            // 默认文件把旧的标量键升级成了节（foo: 1 → foo.bar: 2）时，
            // user.set("foo.bar") 会静默把用户的 foo 值替换成 section——宁可跳过，不覆盖用户数据
            if (hasScalarAncestor(user, path)) continue;
            // 先记下哪些上级节是这次才建的：它们的说明文字要从默认文件带过来
            for (String ancestor : ancestors(path)) {
                if (!user.contains(ancestor)) sectionsCreated.add(ancestor);
            }
            user.set(path, defaults.get(path));
            copyComments(defaults, user, path);
            added.add(path);
        }
        for (String section : sectionsCreated) {
            copyComments(defaults, user, section);
        }
        if (added.isEmpty()) return added;

        Path target = userFile.toPath();
        if (Files.exists(target)) {
            Files.copy(target, target.resolveSibling(target.getFileName() + ".bak"),
                    StandardCopyOption.REPLACE_EXISTING);
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            user.save(tmp.toFile());
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            // 保存/移动失败时别把半成品留在数据目录；成功移动后 tmp 已不存在，删除是无害的
            Files.deleteIfExists(tmp);
        }
        return added;
    }

    private static void copyComments(YamlConfiguration from, YamlConfiguration to, String path) {
        List<String> comments = from.getComments(path);
        if (comments != null && !comments.isEmpty()) to.setComments(path, comments);
        List<String> inline = from.getInlineComments(path);
        if (inline != null && !inline.isEmpty()) to.setInlineComments(path, inline);
    }

    /** 默认配置的全部叶子路径（深度优先、按默认文件顺序；列表整体算一个叶子）。 */
    static List<String> leafPaths(ConfigurationSection section, String prefix) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : section.getValues(false).entrySet()) {
            String path = prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey();
            if (e.getValue() instanceof ConfigurationSection sub) {
                out.addAll(leafPaths(sub, path));
            } else {
                out.add(path);
            }
        }
        return out;
    }

    /** "a.b.c" → ["a", "a.b"]。 */
    static List<String> ancestors(String path) {
        List<String> out = new ArrayList<>();
        int at = path.indexOf('.');
        while (at >= 0) {
            out.add(path.substring(0, at));
            at = path.indexOf('.', at + 1);
        }
        return out;
    }

    /** 用户文件里 path 的某个上级节是标量（不是配置节）——不能往它下面补键。 */
    private static boolean hasScalarAncestor(ConfigurationSection user, String path) {
        for (String ancestor : ancestors(path)) {
            if (user.contains(ancestor) && !user.isConfigurationSection(ancestor)) return true;
        }
        return false;
    }
}
