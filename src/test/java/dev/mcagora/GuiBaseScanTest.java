package dev.mcagora;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "GUI 统一基座"检查（Phase 3 门禁"GUI 通用基座：单一监听器路由、无重复监听器"的可复跑扫描）：
 * 所有箱子 GUI 容器都继承 MenuHolder，箱子点击/拖拽事件只由 MenuListener 处理。
 * P1 公会面板原为独立的 GuildMenuHolder/GuildGuiListener，收尾时已并入基座。
 */
class GuiBaseScanTest {

    private static final String MENU_LISTENER = "MenuListener.java";
    private static final String MENU_HOLDER = "MenuHolder.java";

    @Test
    void allGuiHoldersExtendMenuHolder() throws IOException {
        // 直接 implements InventoryHolder 的只允许是 MenuHolder 本身，其余 GUI 容器须经它继承
        Path root = Path.of("src", "main", "java");
        assertTrue(Files.isDirectory(root), "需在项目根目录运行（mvn test）");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                String content;
                try {
                    content = Files.readString(p);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                if (content.contains("implements InventoryHolder")
                        && !p.getFileName().toString().equals(MENU_HOLDER)) {
                    violations.add(p.toString());
                }
            });
        }
        assertTrue(violations.isEmpty(),
                "以下 GUI 容器未走 MenuHolder 基座（点击不会进入单一监听器路由）：" + violations);
        // 反向自检：扫描器本身有效——MenuHolder 内确实存在 implements InventoryHolder
        assertTrue(Files.readString(root.resolve("dev/mcagora/gui/" + MENU_HOLDER))
                        .contains("implements InventoryHolder"),
                "扫描器自检失败：MenuHolder 应实现 InventoryHolder");
    }

    @Test
    void inventoryEventsRoutedOnlyByMenuListener() throws IOException {
        // 补充约束：箱子点击/拖拽事件不允许自带 @EventHandler 监听（会与 MenuListener 重复取消/路由）；
        // 各 GUI 只在 MenuHolder.handleClick 里处理点击
        Path root = Path.of("src", "main", "java");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                String content;
                try {
                    content = Files.readString(p);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                boolean inventoryEvents = content.contains("InventoryClickEvent")
                        || content.contains("InventoryDragEvent");
                if (content.contains("@EventHandler") && inventoryEvents
                        && !p.getFileName().toString().equals(MENU_LISTENER)) {
                    violations.add(p.toString());
                }
            });
        }
        assertTrue(violations.isEmpty(),
                "以下文件自带箱子事件监听器（点击必须统一经 MenuListener 路由）：" + violations);
        // 反向自检：MenuListener 内确实存在 @EventHandler + InventoryClickEvent
        String menuListener = Files.readString(root.resolve("dev/mcagora/gui/" + MENU_LISTENER));
        assertTrue(menuListener.contains("@EventHandler") && menuListener.contains("InventoryClickEvent"),
                "扫描器自检失败：MenuListener 应处理 InventoryClickEvent");
    }
}
