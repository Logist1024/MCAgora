package dev.mcagora.config;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * messages.yml 文案：& 颜色代码；占位符 %name% 按出现顺序用参数值依次填充
 * （键名仅作文档说明）。Result.fail(code, args...) 的 args 即按此顺序填充。
 */
public final class Messages {

    private static final Pattern PLACEHOLDER = Pattern.compile("%[^%]+%");

    private final JavaPlugin plugin;
    private final Map<String, String> cache = new ConcurrentHashMap<>();
    private volatile String prefix = "";

    private Messages(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public static Messages load(JavaPlugin plugin) {
        Messages m = new Messages(plugin);
        m.reload();
        return m;
    }

    public void reload() {
        File file = new File(plugin.getDataFolder(), "messages.yml");
        if (!file.exists()) {
            plugin.saveResource("messages.yml", false);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        cache.clear();
        // 仅接受两级 section.key 叶子字符串节点；根级 prefix 单独处理
        for (String top : yaml.getKeys(false)) {
            if (!yaml.isConfigurationSection(top)) continue;
            for (String sub : yaml.getConfigurationSection(top).getKeys(false)) {
                String path = top + "." + sub;
                if (!yaml.isConfigurationSection(path)) {
                    String v = yaml.getString(path);
                    if (v != null) cache.put(path, v);
                }
            }
        }
        String p = yaml.getString("prefix", "");
        prefix = ChatColor.translateAlternateColorCodes('&', p == null ? "" : p);
    }

    /** 文案（颜色代码 + 占位符按序替换），不带前缀。 */
    public String raw(String key, Object... args) {
        String tpl = cache.get(key);
        if (tpl == null) return key;
        String s = tpl;
        for (Object a : args) {
            String value = a == null ? "" : String.valueOf(a);
            Matcher m = PLACEHOLDER.matcher(s);
            if (!m.find()) break;
            s = new StringBuilder(s).replace(m.start(), m.end(), value).toString();
        }
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    public String prefixRaw() {
        return prefix;
    }

    /** 带前缀发送。 */
    public void send(CommandSender to, String key, Object... args) {
        to.sendMessage(prefix + raw(key, args));
    }

    /** 无前缀发送（如公会频道广播）。 */
    public void sendPlain(CommandSender to, String key, Object... args) {
        to.sendMessage(raw(key, args));
    }

    /** 失败的 Result 直接按其 code+args 发送。 */
    public void sendFail(CommandSender to, dev.mcagora.util.Result<?> r) {
        send(to, r.code, r.args);
    }

    public String prefix() {
        return ChatColor.translateAlternateColorCodes('&', prefix);
    }
}
