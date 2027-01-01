package dev.mcagora.listener;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 主线程累加；队列只在已确认事务失败时放回。按事件日归并，跨午夜重试不污染次日。 */
final class ProgressBuffer {
    record Key(UUID owner, String type, LocalDate day) {}
    record Batch(Key key, int delta, long at) {}
    private final Map<Key, Batch> pending = new HashMap<>();

    void record(UUID owner, String type, long now, ZoneId zone) {
        var key = new Key(owner, type, Instant.ofEpochMilli(now).atZone(zone).toLocalDate());
        restore(new Batch(key, 1, now));
    }

    synchronized void restore(Batch batch) {
        pending.merge(batch.key(), batch, (left, right) -> new Batch(left.key(),
                Math.addExact(left.delta(), right.delta()), Math.min(left.at(), right.at())));
    }

    synchronized List<Batch> take(UUID owner) {
        var batches = new ArrayList<Batch>();
        var iterator = pending.values().iterator();
        while (iterator.hasNext()) {
            var batch = iterator.next();
            if (owner == null || owner.equals(batch.key().owner())) {
                batches.add(batch);
                iterator.remove();
            }
        }
        return batches;
    }
}
