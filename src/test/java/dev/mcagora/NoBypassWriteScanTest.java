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
 * "无旁路写"检查（任务书 Phase 4 门禁，可复跑扫描）：
 * 除 dev/mcagora/db 包外，没有任何主源码代码直接获取写连接（writeConnection()），
 * 所有写操作必须经 WriteQueue 提交（§11.3/§11.6）。测试源码（TestEnv 等）不在扫描范围。
 */
class NoBypassWriteScanTest {

    @Test
    void writeConnectionOnlyUsedInsideDbPackage() throws IOException {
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
                if (content.contains("writeConnection(")
                        && !p.toString().replace('\\', '/').contains("dev/mcagora/db/")) {
                    violations.add(p.toString());
                }
            });
        }
        assertTrue(violations.isEmpty(),
                "以下文件绕开了 WriteQueue 直接拿写连接（§11.3 红线）：" + violations);
        // 反向自检：扫描器本身有效——db 包内确实存在 writeConnection 用法
        boolean foundInDb = false;
        try (Stream<Path> files = Files.walk(root.resolve("dev/mcagora/db"))) {
            foundInDb = files.filter(p -> p.toString().endsWith(".java"))
                    .anyMatch(p -> {
                        try {
                            return Files.readString(p).contains("writeConnection(");
                        } catch (IOException e) {
                            return false;
                        }
                    });
        }
        assertTrue(foundInDb, "扫描器自检失败：db 包内应有 writeConnection 用法");
    }

    @Test
    void noDirectJdbcConnectionsOutsideDbPackage() throws IOException {
        // 补充约束：除 db 包（Database.open）与驱动注册外，任何主源码不得自建 JDBC 连接
        // （自建连接 = 绕开单写连接 + 串行队列的防线，§11.3 红线）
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
                String norm = p.toString().replace('\\', '/');
                if (norm.contains("dev/mcagora/db/")) return;
                if (content.contains("DriverManager.getConnection")
                        || content.contains("jdbc:sqlite")) {
                    violations.add(norm);
                }
            });
        }
        assertTrue(violations.isEmpty(),
                "以下文件自建 JDBC 连接（写操作必须走 WriteQueue 串行队列）：" + violations);
    }
}
