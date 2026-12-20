package dev.mcagora;

import dev.mcagora.config.ConfigSync;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置文件补写（D-037）：老版本用户的配置文件缺新键时，原先只是静默用 jar 内默认值，
 * 用户在自己文件里看不到新配置项。约束：缺失的键连同说明一起补进用户文件；
 * 已有的键（含用户改过的值、注释）一律不动；已是最新就不碰文件；改写前留 .bak；
 * 语法有问题的文件不碰；启动与 /gadmin reload 都先补写再加载。
 */
class ConfigSyncTest {

    @TempDir
    Path dir;

    private static final String DEFAULTS = """
            # 文件头说明
            alpha:
              one: 1          # 行尾说明
            # 新功能说明（应随新节一起补过去）
            beta:
              two: 2.50
              list:
                - A
                - B
            """;

    /** 老版本文件：没有 beta 一节，alpha.one 被用户改成 9，还有用户自己写的文件头。 */
    private static final String OLD = """
            # 我的配置
            alpha:
              one: 9
            """;

    private Path write(String name, String content) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String resource(String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    private static List<String> merge(Path file, String defaults) throws IOException {
        return ConfigSync.mergeMissing(file.toFile(), defaults);
    }

    private static YamlConfiguration load(Path file) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        return yaml;
    }

    private static String commentsOf(YamlConfiguration yaml, String path) {
        return yaml.getComments(path) == null ? "" : String.join("\n", yaml.getComments(path));
    }

    @Test
    void missingKeysAreAppendedAndUserValuesKept() throws Exception {
        Path file = write("config.yml", OLD);
        List<String> added = merge(file, DEFAULTS);
        assertEquals(List.of("beta.two", "beta.list"), added);
        YamlConfiguration merged = load(file);
        assertEquals(9, merged.getInt("alpha.one"), "用户改过的值不能动");
        assertEquals(2.5, merged.getDouble("beta.two"));
        assertEquals(List.of("A", "B"), merged.getStringList("beta.list"));
        // 用户原有的文件头说明还在；新节的说明跟着补过去
        String text = read(file);
        assertTrue(text.contains("# 我的配置"), "用户自己的说明丢了");
        assertTrue(text.contains("# 新功能说明（应随新节一起补过去）"), "新节的说明没带过来");
        // 原文件留了备份
        assertEquals(OLD, read(file.resolveSibling("config.yml.bak")));
    }

    @Test
    void upToDateFileIsNotTouched() throws Exception {
        Path file = write("config.yml", DEFAULTS);
        List<String> added = merge(file, DEFAULTS);
        assertTrue(added.isEmpty());
        assertEquals(DEFAULTS, read(file));
        assertFalse(Files.exists(file.resolveSibling("config.yml.bak")), "没有补写就不该留备份");
        // 已有键的行尾说明不因为默认文件里有说明而被改写
        Path custom = write("other.yml", "# 我的配置\nalpha:\n  one: 9\n");
        merge(custom, DEFAULTS);
        assertEquals(9, load(custom).getInt("alpha.one"));
    }

    @Test
    void brokenFileIsLeftAlone() throws Exception {
        String broken = "alpha: [unclosed\n";
        Path file = write("config.yml", broken);
        assertThrows(IOException.class, () -> merge(file, DEFAULTS));
        assertEquals(broken, read(file), "语法有问题的文件不能被改动");
        assertFalse(Files.exists(file.resolveSibling("config.yml.bak")));
    }

    @Test
    void missingFileGetsTheFullDefaults() throws Exception {
        Path file = dir.resolve("config.yml");
        List<String> added = merge(file, DEFAULTS);
        assertEquals(List.of("alpha.one", "beta.two", "beta.list"), added);
        assertEquals(1, load(file).getInt("alpha.one"));
        assertEquals(List.of("A", "B"), load(file).getStringList("beta.list"));
        assertFalse(Files.exists(file.resolveSibling("config.yml.bak")), "原本不存在的文件没有东西可备份");
    }

    /** 默认文件里没有值的空键不算"缺配置项"（补不出东西，也不该每次启动都报补写）。 */
    @Test
    void emptyDefaultKeysAreSkipped() throws Exception {
        Path file = write("x.yml", "a: 1\n");
        assertTrue(merge(file, "a: 1\nblank:\n").isEmpty());
    }

    /** 用户文件里 foo 是标量、默认文件新增了 foo.bar：不能把用户的标量静默替换成配置节。 */
    @Test
    void scalarAncestorIsNotOverwritten() throws Exception {
        Path file = write("x.yml", "foo: 用户自己写的值\n");
        assertTrue(merge(file, "foo:\n  bar: 2\n").isEmpty());
        assertEquals("用户自己写的值", load(file).getString("foo"));
        assertFalse(Files.exists(file.resolveSibling("x.yml.bak")), "没补写就不该留备份");
    }

    // ---------- 真实的内置配置文件 ----------

    /** jar 里的 5 个配置文件对自身补写应无任何改动（各种结构都能被正确遍历）。 */
    @Test
    void bundledFilesAreAlreadyComplete() throws Exception {
        for (String name : List.of("config.yml", "messages.yml", "shop.yml",
                "special-items.yml", "item-names.yml")) {
            String defaults = resource("src/main/resources/" + name);
            Path file = write(name, defaults);
            List<String> added = merge(file, defaults);
            assertTrue(added.isEmpty(), name + " 不应有缺失键：" + added);
            assertFalse(Files.exists(file.resolveSibling(name + ".bak")));
        }
    }

    /** 老版 config.yml（没有 special / web 等后加的节）：新键补进去，用户改过的值保留。 */
    @Test
    void oldConfigGainsTheNewSections() throws Exception {
        Path file = write("config.yml", "timezone: Asia/Shanghai\ndebug: true\n");
        List<String> added = merge(file, resource("src/main/resources/config.yml"));
        assertTrue(added.contains("special.catalog-file") && added.contains("web.port")
                && added.contains("web.modules.shopmarket"));
        assertFalse(added.contains("timezone") || added.contains("debug"), "已有的键不应被补写");
        YamlConfiguration merged = load(file);
        assertTrue(merged.getBoolean("debug"), "用户改过的值不能动");
        assertEquals("special-items.yml", merged.getString("special.catalog-file"));
        assertEquals(8080, merged.getInt("web.port"));
        assertEquals("readwrite", merged.getString("web.modules.shopmarket"));
        assertEquals(List.of("WITHER", "WARDEN", "ELDER_GUARDIAN", "RAVAGER", "EVOKER"),
                merged.getStringList("drops.elite-types"));
        assertEquals("&7 McAgora 服务器法定货币", merged.getStringList("coin-item.lore").get(0));
        // 新键的行尾说明跟着补过去
        List<String> inline = merged.getInlineComments("special.catalog-file");
        assertTrue(inline != null && String.join(" ", inline).contains("特殊物品目录"),
                "新键的行尾说明没带过来");
    }

    /** 老版 messages.yml：后加的文案键被补上；用户改过的文案不被覆盖；文件头说明保留。 */
    @Test
    void oldMessagesGainNewKeys() throws Exception {
        String old = """
                # McAgora 文案（用户文件）
                daily:
                  checkin-ok: "&a我自定义的签到文案 %reward%"
                  already-checked: "&7今天已经签到过了。"
                tasks:
                  gui-title: "&8每日任务"
                """;
        Path file = write("messages.yml", old);
        List<String> added = merge(file, resource("src/main/resources/messages.yml"));
        assertTrue(added.contains("tasks.done") && added.contains("tasks.all-done"));
        assertFalse(added.contains("daily.checkin-ok") || added.contains("tasks.gui-title"));
        YamlConfiguration merged = load(file);
        assertEquals("&a我自定义的签到文案 %reward%", merged.getString("daily.checkin-ok"),
                "用户改过的文案不能被覆盖");
        assertEquals("&a任务完成：%task% &a，奖励 &e%reward% 金币&a已入账。", merged.getString("tasks.done"));
        assertEquals("&8每日任务", merged.getString("tasks.gui-title"));
        assertTrue(read(file).startsWith("# McAgora 文案（用户文件）"), "用户文件的说明应保留在开头");
    }

    /** 插件接入：启动与 /gadmin reload 都是先补写再加载；5 个配置文件全覆盖。 */
    @Test
    void pluginSyncsEveryConfigFileBeforeLoading() throws IOException {
        String src = resource("src/main/java/dev/mcagora/McAgoraPlugin.java");
        int enable = src.indexOf("public void onEnable()");
        int reload = src.indexOf("public void reloadAll()");
        int sync = src.indexOf("private void syncConfig(String fileName)");
        assertTrue(enable >= 0 && reload > enable && sync > reload, "扫描器自检失败：方法已改名");
        String onEnable = src.substring(enable, reload);
        int cfgSync = onEnable.indexOf("syncConfig(\"config.yml\")");
        int cfgLoad = onEnable.indexOf("config = PluginConfig.load(this)");
        int msgSync = onEnable.indexOf("syncConfig(\"messages.yml\")");
        int msgLoad = onEnable.indexOf("messages = Messages.load(this)");
        assertTrue(cfgSync >= 0 && cfgLoad > cfgSync, "启动时应先补写 config.yml 再解析");
        assertTrue(msgSync >= 0 && msgLoad > msgSync, "启动时应先补写 messages.yml 再加载");
        String reloadBody = src.substring(reload, sync);
        assertTrue(reloadBody.contains("syncConfig(\"config.yml\")")
                && reloadBody.contains("syncConfig(\"messages.yml\")"), "/gadmin reload 也应先补写再加载");
        // README 约定特殊物品目录可热重载：此前只在启动时读
        assertTrue(reloadBody.contains("specialCatalog = loadSpecialCatalog()"),
                "/gadmin reload 应重读 special-items.yml");
        // 目录类文件在各自的加载方法里先补写
        for (String[] method : List.of(
                new String[]{"private ShopCatalog loadShopCatalog()", "syncConfig(\"shop.yml\")"},
                new String[]{"private SpecialCatalog loadSpecialCatalog()", "syncConfig(\"special-items.yml\")"},
                new String[]{"private dev.mcagora.market.ItemNames loadItemNames()", "syncConfig(\"item-names.yml\")"})) {
            int at = src.indexOf(method[0]);
            assertTrue(at >= 0 && src.indexOf(method[1], at) >= 0,
                    "加载方法里没有先补写：" + method[0]);
        }
    }
}
