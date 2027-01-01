package dev.mcagora;

import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Result;

/** 初始化阶段不开放依赖命令、HTTP、监听或周期任务。 */
final class Startup {
    @FunctionalInterface interface Step { void run() throws Exception; }

    static void start(WriteQueue queue, WriteQueue.DbJob<Void> migrate, Step initialize, Step activate)
            throws Exception {
        require(queue.joinNow(migrate), "Schema 迁移");
        initialize.run();
        activate.run();
    }

    static <T> T require(Result<T> result, String stage) {
        if (result == null || !result.ok) {
            throw new IllegalStateException(stage + "失败：" + (result == null ? "无结果" : result.code));
        }
        return result.value;
    }

    private Startup() {}
}
