package dev.mcagora.config;

import dev.mcagora.market.ItemCodec;
import dev.mcagora.util.RichText;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.TranslatableComponent;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * messages.yml 文案：& 颜色代码；占位符 %name% 按出现顺序用参数值依次填充
 * （键名仅作文档说明）。Result.fail(code, args...) 的 args 即按此顺序填充。
 * 实参是 {@link ItemCodec.ItemName}（原版物品名）时，该占位符不发死文本，
 * 而是发翻译键交给客户端按本地语言渲染（D-029，切分见 {@link RichText}）。
 */
public final class Messages {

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
        // 升级平滑：用户旧文件缺的新键回退到 jar 内置默认文案
        YamlConfiguration defaults = new YamlConfiguration();
        try (var reader = new java.io.InputStreamReader(
                plugin.getResource("messages.yml"), java.nio.charset.StandardCharsets.UTF_8)) {
            defaults = YamlConfiguration.loadConfiguration(reader);
        } catch (Exception ignored) {
            // 内置资源读取失败时仅使用用户文件
        }
        cache.clear();
        // 仅接受两级 section.key 叶子字符串节点；根级 prefix 单独处理
        for (String top : defaults.getKeys(false)) {
            if (!defaults.isConfigurationSection(top)) continue;
            for (String sub : defaults.getConfigurationSection(top).getKeys(false)) {
                String path = top + "." + sub;
                if (!yaml.isConfigurationSection(path) && !defaults.isConfigurationSection(path)) {
                    String v = yaml.getString(path, defaults.getString(path));
                    if (v != null) cache.put(path, v);
                }
            }
        }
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
        return ChatColor.translateAlternateColorCodes('&', RichText.fill(tpl, args, 0, args.length));
    }

    public String prefixRaw() {
        return prefix;
    }

    /** 带前缀发送。实参里有客户端本地化的物品名（{@link ItemCodec.ItemName}）时走富文本。 */
    public void send(CommandSender to, String key, Object... args) {
        int at = localizedArg(args);
        if (at < 0 || !(to instanceof Player player)) {
            to.sendMessage(prefix + raw(key, args));
            return;
        }
        sendLocalized(player, key, at, args);
    }

    /** 无前缀发送（如公会频道广播）。 */
    public void sendPlain(CommandSender to, String key, Object... args) {
        to.sendMessage(raw(key, args));
    }

    /**
     * 发送整行可点击文案（D-038）：整行附加 ClickEvent。
     * action 为 OPEN_URL / COPY_TO_CLIPBOARD / SUGGEST_COMMAND 等；
     * 非玩家发送者退化为普通文本。
     */
    public void sendClick(CommandSender to, String key,
                          net.md_5.bungee.api.chat.ClickEvent.Action action,
                          String value, String hoverText, Object... args) {
        String legacy = prefix + raw(key, args);
        if (!(to instanceof Player player)) {
            to.sendMessage(legacy);
            return;
        }
        BaseComponent[] comps = TextComponent.fromLegacyText(legacy);
        net.md_5.bungee.api.chat.ClickEvent click =
                new net.md_5.bungee.api.chat.ClickEvent(action, value);
        net.md_5.bungee.api.chat.HoverEvent hover = hoverText == null ? null
                : new net.md_5.bungee.api.chat.HoverEvent(
                        net.md_5.bungee.api.chat.HoverEvent.Action.SHOW_TEXT,
                        new net.md_5.bungee.api.chat.ComponentBuilder(hoverText).create());
        for (BaseComponent c : comps) {
            c.setClickEvent(click);
            if (hover != null) c.setHoverEvent(hover);
        }
        player.spigot().sendMessage(comps);
    }

    /** 点击在浏览器打开链接。 */
    public void sendUrl(CommandSender to, String key, String url, Object... args) {
        sendClick(to, key, net.md_5.bungee.api.chat.ClickEvent.Action.OPEN_URL,
                url, "点击在浏览器打开", withFirst(url, args));
    }

    /** 点击复制文本到剪贴板（令牌等）；显示的文本即被复制的文本。 */
    public void sendCopy(CommandSender to, String key, String value, Object... args) {
        sendClick(to, key, net.md_5.bungee.api.chat.ClickEvent.Action.COPY_TO_CLIPBOARD,
                value, "点击复制", withFirst(value, args));
    }

    /** 点击把命令填入聊天输入框（不直接执行）。 */
    public void sendSuggest(CommandSender to, String key, String command, Object... args) {
        sendClick(to, key, net.md_5.bungee.api.chat.ClickEvent.Action.SUGGEST_COMMAND,
                command, "点击填入命令", args);
    }

    /** 把点击值本身也作为第一个占位符实参（链接/令牌文案里 %url%、%token% 即取该值）。 */
    private static Object[] withFirst(String first, Object[] rest) {
        Object[] out = new Object[rest.length + 1];
        out[0] = first;
        System.arraycopy(rest, 0, out, 1, rest.length);
        return out;
    }

    /** 失败的 Result 直接按其 code+args 发送。 */
    public void sendFail(CommandSender to, dev.mcagora.util.Result<?> r) {
        send(to, r.code, r.args);
    }

    public String prefix() {
        return ChatColor.translateAlternateColorCodes('&', prefix);
    }

    /** 需要客户端本地化的首个实参下标（无则 -1）。 */
    private static int localizedArg(Object[] args) {
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof ItemCodec.ItemName name && name.translationKey() != null) return i;
        }
        return -1;
    }

    /** 三段组装：前段 legacy 文本 + 翻译键（沿用切口样式）+ 补回样式的后段。 */
    private void sendLocalized(Player player, String key, int index, Object[] args) {
        String tpl = cache.get(key);
        if (tpl == null) {
            player.sendMessage(prefix + key);
            return;
        }
        RichText.Parts parts = RichText.split(
                ChatColor.translateAlternateColorCodes('&', tpl), prefix, index, args);
        // 自定义文案把 %item% 删了：split 退化为整句普通填充，不能再追加翻译组件（会重复显示名字）
        if (!parts.cut()) {
            player.sendMessage(prefix + raw(key, args));
            return;
        }
        List<BaseComponent> out = new ArrayList<>();
        if (!parts.before().isEmpty()) {
            out.addAll(Arrays.asList(TextComponent.fromLegacyText(parts.before())));
        }
        TranslatableComponent name = new TranslatableComponent(
                ((ItemCodec.ItemName) args[index]).translationKey());
        applyStyle(name, parts.atName());
        out.add(name);
        if (!parts.after().isEmpty()) {
            out.addAll(Arrays.asList(TextComponent.fromLegacyText(parts.after())));
        }
        player.spigot().sendMessage(out.toArray(new BaseComponent[0]));
    }

    private static void applyStyle(BaseComponent c, RichText.Style s) {
        if (s.color() != null) {
            c.setColor(s.color().length() == 1
                    ? net.md_5.bungee.api.ChatColor.getByChar(s.color().charAt(0))
                    : net.md_5.bungee.api.ChatColor.of(s.color()));
        }
        c.setBold(s.bold());
        c.setItalic(s.italic());
        c.setUnderlined(s.underlined());
        c.setStrikethrough(s.struck());
        c.setObfuscated(s.obfuscated());
    }
}
