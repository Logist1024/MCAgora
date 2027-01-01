package dev.mcagora.config;

import java.nio.file.Files;
import java.nio.file.Path;

/** 启动时一次性选择配置/数据库根。绝不因测试配置缺失回退到生产目录。 */
public final class RuntimeFiles {
    private RuntimeFiles() {}

    public static Path directory(Path root, String profile) {
        return switch (profile) {
            case "production" -> root;
            case "development", "test" -> child(child(root, "profiles"), profile);
            default -> throw new IllegalStateException("mcagora.profile 仅支持 production、development 或 test，拒绝启动");
        };
    }

    public static Path child(Path root, String file) {
        Path path = root.resolve(file);
        if (Files.isSymbolicLink(path)) throw new IllegalStateException("配置/数据路径不可为符号链接：" + file);
        return path;
    }

    static Path database(Path root, String file) {
        if (file == null || !file.matches("[\\p{L}0-9_-][\\p{L}0-9_.-]*\\.(db|sqlite|sqlite3)")) {
            throw new IllegalStateException("storage.file 须为当前环境下的 .db、.sqlite 或 .sqlite3 文件名，拒绝切库");
        }
        for (String suffix : new String[]{"-wal", "-shm", "-journal"}) child(root, file + suffix);
        return child(root, file);
    }
}
