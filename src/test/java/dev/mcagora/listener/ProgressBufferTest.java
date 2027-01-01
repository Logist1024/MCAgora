package dev.mcagora.listener;

import dev.mcagora.support.TestEnv;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProgressBufferTest {
    @Test void rolledBackBatchSurvivesNewEventsAndMidnight() throws Exception {
        var buffer = new ProgressBuffer();
        var owner = TestEnv.uuid(1);
        long at = TestEnv.millis("2026-12-20T23:59");
        try (var env = TestEnv.create()) {
            env.seed(owner, "tester", at);
            String type = TaskService.TYPE_GATHER;
            buffer.record(owner, type, at, TestEnv.ZONE);
            var batch = buffer.take(owner).getFirst();
            assertTrue(buffer.take(owner).isEmpty());
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) {
                    s.execute("CREATE TEMP TRIGGER reject_task BEFORE INSERT ON player_tasks "
                            + "BEGIN SELECT RAISE(ABORT, 'M1: reject progress'); END");
                }
                return Result.success(null);
            }).ok);
            var result = env.tasks.flushProgress(owner, type, batch.delta(), batch.at()).join();
            assertFalse(result.ok);
            buffer.record(owner, type, at + 1, TestEnv.ZONE);
            buffer.record(owner, type, at + 60_000, TestEnv.ZONE);
            buffer.restore(batch);
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) { s.execute("DROP TRIGGER reject_task"); }
                return Result.success(null);
            }).ok);
            for (var retry : buffer.take(null)) {
                TestEnv.awaitOk(env.tasks.flushProgress(owner, type, retry.delta(), retry.at()));
            }
            for (long day : new long[]{at, at + 60_000}) {
                var task = env.tasks.tasksOf(owner, day).join().stream()
                        .filter(t -> type.equals(t.type())).findFirst().orElseThrow();
                assertEquals(day == at ? 2 : 1, task.progress());
            }
        }
    }
}
